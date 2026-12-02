//! StreamStore: SQLite persistence for resolved URLs, visitor data, nsig
//! LRU, and PO tokens. 1:1 port of
//! `server/src/slices/stream/store.js` (same schema, same WAL pragmas, so
//! the Node and Rust servers can share a data dir).

use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

use rusqlite::Connection;

fn now_ms() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

#[derive(Debug, Clone, Default)]
pub struct StoredDescriptor {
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

pub struct StreamStore {
    conn: std::sync::Mutex<Connection>,
}

impl StreamStore {
    pub fn open(db_path: Option<&Path>, in_memory: bool) -> anyhow_like::Result<Self> {
        let conn = if in_memory {
            Connection::open_in_memory()?
        } else {
            let path: PathBuf = match db_path {
                Some(p) => p.to_path_buf(),
                None => {
                    let dirs = crate::config::resolve_data_dir();
                    dirs.root.join("store.sqlite")
                }
            };
            if let Some(parent) = path.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            Connection::open(&path)?
        };

        if !in_memory {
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

            CREATE TABLE IF NOT EXISTS player_cache (
              hash TEXT PRIMARY KEY,
              sigFn TEXT NOT NULL,
              nsigFn TEXT NOT NULL,
              updatedAt INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS visitor_tokens (
              id TEXT PRIMARY KEY,
              visitorData TEXT NOT NULL,
              expiresAt INTEGER NOT NULL,
              updatedAt INTEGER NOT NULL
            );

            CREATE TABLE IF NOT EXISTS nsig_lru (
              input TEXT PRIMARY KEY,
              output TEXT NOT NULL,
              lastUsedAt INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_nsig_last_used ON nsig_lru(lastUsedAt);

            CREATE TABLE IF NOT EXISTS po_tokens (
              videoId TEXT PRIMARY KEY,
              token TEXT NOT NULL,
              mintedAt INTEGER NOT NULL,
              expiresAt INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS idx_po_expires ON po_tokens(expiresAt);
            "#,
        )?;

        // Migration: ensure plane and isSabr columns exist on existing DBs.
        let _ = conn.execute("ALTER TABLE resolved_urls ADD COLUMN plane TEXT DEFAULT 'fast';", []);
        let _ = conn.execute(
            "ALTER TABLE resolved_urls ADD COLUMN isSabr INTEGER DEFAULT 0;",
            [],
        );

        Ok(Self {
            conn: std::sync::Mutex::new(conn),
        })
    }

    /// Get resolved URL descriptor if valid and not expiring within
    /// `safety_margin_ms` (default 60 s).
    pub fn get_resolved_url(&self, video_id: &str, safety_margin_ms: i64) -> Option<StoredDescriptor> {
        if video_id.is_empty() {
            return None;
        }
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let row = conn
            .query_row(
                "SELECT videoId, itag, targetUrl, expiresAt, client, mimeType, durationMs, contentLength, title, artist, plane, isSabr FROM resolved_urls WHERE videoId = ?1",
                rusqlite::params![video_id],
                |row| {
                    Ok(StoredDescriptor {
                        video_id: row.get(0)?,
                        itag: row.get(1)?,
                        target_url: row.get(2)?,
                        expires_at: row.get(3)?,
                        client: row.get(4)?,
                        mime_type: row.get(5)?,
                        duration_ms: row.get(6)?,
                        content_length: row.get(7)?,
                        title: row.get(8)?,
                        artist: row.get(9)?,
                        plane: row.get::<_, Option<String>>(10)?.unwrap_or_else(|| "fast".into()),
                        is_sabr: row.get::<_, Option<i64>>(11)?.map(|v| v != 0).unwrap_or(false),
                    })
                },
            )
            .ok()?;

        let now = now_ms();
        if row.expires_at <= now + safety_margin_ms {
            let _ = conn.execute(
                "DELETE FROM resolved_urls WHERE videoId = ?1",
                rusqlite::params![video_id],
            );
            return None;
        }
        Some(row)
    }

    pub fn set_resolved_url(&self, desc: &StoredDescriptor) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let now = now_ms();
        let expires_at = if desc.expires_at > 0 {
            desc.expires_at
        } else {
            now + 5 * 3600 * 1000
        };
        let _ = conn.execute(
            "INSERT INTO resolved_urls (videoId, itag, targetUrl, expiresAt, client, mimeType, durationMs, contentLength, title, artist, plane, isSabr, createdAt)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
             ON CONFLICT(videoId) DO UPDATE SET
               itag=excluded.itag,
               targetUrl=excluded.targetUrl,
               expiresAt=excluded.expiresAt,
               client=excluded.client,
               mimeType=excluded.mimeType,
               durationMs=excluded.durationMs,
               contentLength=excluded.contentLength,
               title=excluded.title,
               artist=excluded.artist,
               plane=excluded.plane,
               isSabr=excluded.isSabr,
               createdAt=excluded.createdAt",
            rusqlite::params![
                desc.video_id,
                desc.itag,
                desc.target_url,
                expires_at,
                desc.client,
                desc.mime_type,
                desc.duration_ms,
                desc.content_length,
                desc.title,
                desc.artist,
                desc.plane,
                if desc.is_sabr { 1 } else { 0 },
                now
            ],
        );
    }

    pub fn delete_resolved_url(&self, video_id: &str) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let _ = conn.execute("DELETE FROM resolved_urls WHERE videoId = ?1", [video_id]);
    }

    pub fn purge_expired(&self) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let now = now_ms();
        let _ = conn.execute("DELETE FROM resolved_urls WHERE expiresAt <= ?1", rusqlite::params![now]);
        let _ = conn.execute("DELETE FROM po_tokens WHERE expiresAt <= ?1", rusqlite::params![now]);
    }

    pub fn get_visitor(&self, id: &str) -> Option<String> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        conn.query_row(
            "SELECT visitorData, expiresAt FROM visitor_tokens WHERE id = ?1",
            rusqlite::params![id],
            |row| {
                let data: String = row.get(0)?;
                let expires_at: i64 = row.get(1)?;
                Ok((data, expires_at))
            },
        )
        .ok()
        .filter(|(_, exp)| *exp > now_ms())
        .map(|(data, _)| data)
    }

    pub fn set_visitor(&self, id: &str, visitor_data: &str, ttl_ms: i64) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let now = now_ms();
        let _ = conn.execute(
            "INSERT INTO visitor_tokens (id, visitorData, expiresAt, updatedAt)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(id) DO UPDATE SET
               visitorData=excluded.visitorData,
               expiresAt=excluded.expiresAt,
               updatedAt=excluded.updatedAt",
            rusqlite::params![id, visitor_data, now + ttl_ms, now],
        );
    }

    pub fn get_nsig(&self, input: &str) -> Option<String> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let out: Option<String> = conn
            .query_row(
                "SELECT output FROM nsig_lru WHERE input = ?1",
                rusqlite::params![input],
                |row| row.get(0),
            )
            .ok();
        if out.is_some() {
            let now = now_ms();
            let _ = conn.execute(
                "UPDATE nsig_lru SET lastUsedAt = ?1 WHERE input = ?2",
                rusqlite::params![now, input],
            );
        }
        out
    }

    pub fn set_nsig(&self, input: &str, output: &str, max_entries: i64) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let now = now_ms();
        let _ = conn.execute(
            "INSERT INTO nsig_lru (input, output, lastUsedAt)
             VALUES (?1, ?2, ?3)
             ON CONFLICT(input) DO UPDATE SET
               output=excluded.output,
               lastUsedAt=excluded.lastUsedAt",
            rusqlite::params![input, output, now],
        );
        let count: i64 = conn
            .query_row("SELECT COUNT(*) FROM nsig_lru", [], |row| row.get(0))
            .unwrap_or(0);
        if count > max_entries {
            let excess = count - max_entries;
            let _ = conn.execute(
                "DELETE FROM nsig_lru WHERE input IN (
                   SELECT input FROM nsig_lru ORDER BY lastUsedAt ASC LIMIT ?1
                 )",
                rusqlite::params![excess],
            );
        }
    }

    pub fn get_po_token(&self, video_id: &str) -> Option<String> {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let row: Option<(String, i64)> = conn
            .query_row(
                "SELECT token, expiresAt FROM po_tokens WHERE videoId = ?1",
                rusqlite::params![video_id],
                |r| Ok((r.get(0)?, r.get(1)?)),
            )
            .ok();
        match row {
            Some((token, expires_at)) => {
                if expires_at <= now_ms() {
                    let _ = conn.execute(
                        "DELETE FROM po_tokens WHERE videoId = ?1",
                        rusqlite::params![video_id],
                    );
                    None
                } else {
                    Some(token)
                }
            }
            None => None,
        }
    }

    pub fn set_po_token(&self, video_id: &str, token: &str, ttl_secs: i64) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let now = now_ms();
        let _ = conn.execute(
            "INSERT INTO po_tokens (videoId, token, mintedAt, expiresAt)
             VALUES (?1, ?2, ?3, ?4)
             ON CONFLICT(videoId) DO UPDATE SET
               token=excluded.token,
               mintedAt=excluded.mintedAt,
               expiresAt=excluded.expiresAt",
            rusqlite::params![video_id, token, now, now + ttl_secs * 1000],
        );
    }

    pub fn close(&self) {
        let conn = self.conn.lock().unwrap_or_else(|e| e.into_inner());
        let _ = conn.execute_batch("PRAGMA wal_checkpoint(PASSIVE);");
    }
}

/// Minimal local error alias (avoids pulling anyhow into the dependency
/// tree; rusqlite errors are the only source).
pub mod anyhow_like {
    #[derive(Debug)]
    pub struct Error(pub String);

    impl std::fmt::Display for Error {
        fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
            write!(f, "{}", self.0)
        }
    }

    impl std::error::Error for Error {}

    impl From<rusqlite::Error> for Error {
        fn from(e: rusqlite::Error) -> Self {
            Error(e.to_string())
        }
    }

    pub type Result<T> = std::result::Result<T, Error>;
}

#[cfg(test)]
mod tests {
    use super::*;

    fn store() -> StreamStore {
        StreamStore::open(None, true).unwrap()
    }

    #[test]
    fn resolved_url_roundtrip_with_expiry_margin() {
        let s = store();
        let now = now_ms();
        let desc = StoredDescriptor {
            video_id: "abc".into(),
            itag: 251,
            target_url: "https://rr3---sn-x.googlevideo.com/videoplayback".into(),
            expires_at: now + 3_600_000,
            client: "ANDROID".into(),
            mime_type: Some("audio/webm".into()),
            duration_ms: Some(210_000),
            content_length: Some(4_200_000),
            title: Some("Song".into()),
            artist: Some("Artist".into()),
            plane: "fast".into(),
            is_sabr: false,
        };
        s.set_resolved_url(&desc);
        let got = s.get_resolved_url("abc", 60_000).unwrap();
        assert_eq!(got.target_url, desc.target_url);
        assert_eq!(got.itag, 251);
        assert_eq!(got.title.as_deref(), Some("Song"));

        // Expiry inside the safety margin -> purged.
        let expiring = StoredDescriptor {
            expires_at: now + 10_000,
            ..desc.clone()
        };
        s.set_resolved_url(&expiring);
        assert!(s.get_resolved_url("abc", 60_000).is_none());
    }

    #[test]
    fn visitor_tokens_expire() {
        let s = store();
        s.set_visitor("default", "visitor-data-1", 60_000);
        assert_eq!(s.get_visitor("default").as_deref(), Some("visitor-data-1"));
        s.set_visitor("default", "expired", 0);
        assert!(s.get_visitor("default").is_none());
    }

    #[test]
    fn nsig_lru_evicts_oldest() {
        let s = store();
        s.set_nsig("in1", "out1", 2);
        s.set_nsig("in2", "out2", 2);
        s.set_nsig("in3", "out3", 2);
        // in1 was inserted first but never touched -> evicted.
        assert!(s.get_nsig("in1").is_none());
        assert_eq!(s.get_nsig("in2").as_deref(), Some("out2"));
    }

    #[test]
    fn po_tokens_expire() {
        let s = store();
        s.set_po_token("vid", "tok", 3600);
        assert_eq!(s.get_po_token("vid").as_deref(), Some("tok"));
        s.set_po_token("vid", "tok", 0);
        assert!(s.get_po_token("vid").is_none());
    }
}
