//! SQLite persistence for resolved URLs, visitor data, nsig LRU, PO tokens,
//! and persisted persona health scores across restarts.

use std::path::Path;
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::{params, Connection, OptionalExtension};

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[derive(Debug, Clone)]
pub struct PersistedPersonaHealth {
    pub persona: String,
    pub score: f64,
    pub successes: u64,
    pub errors: u64,
    pub throttles: u64,
    pub last_throttled_at_ms: u64,
    pub quarantined_until_ms: u64,
    pub avg_latency_ms: f64,
}

#[derive(Debug, Clone, Default)]
pub struct StoredUrlRecord {
    pub video_id: String,
    pub itag: i64,
    pub target_url: String,
    pub expires_at: i64,
    pub client: String,
    pub mime_type: Option<String>,
    pub duration_ms: Option<i64>,
    pub content_length: Option<i64>,
    pub title: Option<String>,
    pub artist: Option<String>,
    pub plane: String,
    pub is_sabr: bool,
}

pub struct YtStore {
    conn: Mutex<Connection>,
}

impl YtStore {
    pub fn open(db_path: Option<&Path>, in_memory: bool) -> Result<Self, String> {
        let persistent = !in_memory && db_path.is_some();
        let conn = if in_memory {
            Connection::open_in_memory().map_err(|e| format!("sqlite open_in_memory: {e}"))?
        } else if let Some(p) = db_path {
            if let Some(parent) = p.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            Connection::open(p).map_err(|e| format!("sqlite open {}: {e}", p.display()))?
        } else {
            Connection::open_in_memory().map_err(|e| format!("sqlite open_in_memory: {e}"))?
        };

        if persistent {
            let _ = conn.pragma_update(None, "journal_mode", "WAL");
            let _ = conn.pragma_update(None, "synchronous", "NORMAL");
            let _ = conn.pragma_update(None, "wal_autocheckpoint", 256);
            let _ = conn.pragma_update(None, "busy_timeout", 3000);
            let _ = conn.pragma_update(None, "cache_size", -8000);
        }
        let _ = conn.pragma_update(None, "temp_store", "MEMORY");

        conn.execute_batch(
            r#"
            CREATE TABLE IF NOT EXISTS resolved_urls (
              videoId TEXT PRIMARY KEY,
              itag INTEGER NOT NULL,
              targetUrl TEXT NOT NULL,
              expiresAt INTEGER NOT NULL,
              client TEXT NOT NULL,
              mimeType TEXT,
              durationMs INTEGER,
              contentLength INTEGER,
              title TEXT,
              artist TEXT,
              plane TEXT,
              isSabr INTEGER DEFAULT 0,
              createdAt INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_resolved_expires ON resolved_urls(expiresAt);

            CREATE TABLE IF NOT EXISTS visitor_tokens (
              id TEXT PRIMARY KEY,
              visitorData TEXT NOT NULL,
              expiresAt INTEGER NOT NULL,
              updatedAt INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS persona_health (
              persona TEXT PRIMARY KEY,
              score REAL NOT NULL,
              successes INTEGER NOT NULL,
              errors INTEGER NOT NULL,
              throttles INTEGER NOT NULL,
              lastThrottledAtMs INTEGER NOT NULL,
              quarantinedUntilMs INTEGER NOT NULL,
              avgLatencyMs REAL NOT NULL,
              updatedAt INTEGER NOT NULL
            );
            "#,
        )
        .map_err(|e| format!("sqlite schema init: {e}"))?;

        Ok(Self {
            conn: Mutex::new(conn),
        })
    }

    pub fn load_persona_health(&self) -> Vec<PersistedPersonaHealth> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let mut stmt = match conn.prepare(
            "SELECT persona, score, successes, errors, throttles, lastThrottledAtMs, quarantinedUntilMs, avgLatencyMs FROM persona_health",
        ) {
            Ok(s) => s,
            Err(_) => return Vec::new(),
        };
        let rows = match stmt.query_map([], |row| {
            Ok(PersistedPersonaHealth {
                persona: row.get(0)?,
                score: row.get(1)?,
                successes: row.get::<_, i64>(2)?.max(0) as u64,
                errors: row.get::<_, i64>(3)?.max(0) as u64,
                throttles: row.get::<_, i64>(4)?.max(0) as u64,
                last_throttled_at_ms: row.get::<_, i64>(5)?.max(0) as u64,
                quarantined_until_ms: row.get::<_, i64>(6)?.max(0) as u64,
                avg_latency_ms: row.get(7)?,
            })
        }) {
            Ok(r) => r,
            Err(_) => return Vec::new(),
        };
        rows.filter_map(|r| r.ok()).collect()
    }

    pub fn save_persona_health(&self, h: &PersistedPersonaHealth) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let _ = conn.execute(
            r#"
            INSERT INTO persona_health (
              persona, score, successes, errors, throttles,
              lastThrottledAtMs, quarantinedUntilMs, avgLatencyMs, updatedAt
            ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
            ON CONFLICT(persona) DO UPDATE SET
              score = excluded.score,
              successes = excluded.successes,
              errors = excluded.errors,
              throttles = excluded.throttles,
              lastThrottledAtMs = excluded.lastThrottledAtMs,
              quarantinedUntilMs = excluded.quarantinedUntilMs,
              avgLatencyMs = excluded.avgLatencyMs,
              updatedAt = excluded.updatedAt
            "#,
            params![
                h.persona,
                h.score,
                h.successes as i64,
                h.errors as i64,
                h.throttles as i64,
                h.last_throttled_at_ms as i64,
                h.quarantined_until_ms as i64,
                h.avg_latency_ms,
                now_ms(),
            ],
        );
    }

    pub fn get_visitor(&self, id: &str) -> Option<String> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let row: Option<(String, i64)> = conn
            .query_row(
                "SELECT visitorData, expiresAt FROM visitor_tokens WHERE id = ?1",
                params![id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .optional()
            .ok()
            .flatten();
        match row {
            Some((vd, exp)) if exp > now_ms() => Some(vd),
            _ => None,
        }
    }

    pub fn set_visitor(&self, id: &str, visitor_data: &str, ttl_ms: i64) {
        let now = now_ms();
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let _ = conn.execute(
            r#"
            INSERT INTO visitor_tokens (id, visitorData, expiresAt, updatedAt)
            VALUES (?1, ?2, ?3, ?4)
            ON CONFLICT(id) DO UPDATE SET
              visitorData = excluded.visitorData,
              expiresAt = excluded.expiresAt,
              updatedAt = excluded.updatedAt
            "#,
            params![id, visitor_data, now + ttl_ms, now],
        );
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn persona_health_persists_round_trip() {
        let store = YtStore::open(None, true).unwrap();
        let h = PersistedPersonaHealth {
            persona: "VISIONOS".into(),
            score: 0.92,
            successes: 5,
            errors: 1,
            throttles: 0,
            last_throttled_at_ms: 0,
            quarantined_until_ms: 0,
            avg_latency_ms: 420.5,
        };
        store.save_persona_health(&h);
        let loaded = store.load_persona_health();
        assert_eq!(loaded.len(), 1);
        assert_eq!(loaded[0].persona, "VISIONOS");
        assert_eq!(loaded[0].successes, 5);
    }
}
