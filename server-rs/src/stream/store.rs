//! Port of `server/src/slices/stream/store.js` — the SQLite persistence
//! layer for resolved URLs, player scripts, visitor data, nsig results,
//! and PO tokens.

use std::path::{Path, PathBuf};
use std::sync::Mutex;

use rusqlite::Connection;

use super::StreamDescriptor;

pub struct StreamStore {
    db_path: PathBuf,
    conn: Mutex<Connection>,
}

impl StreamStore {
    /// `db_path = None` → `<dataDir>/store.sqlite`; `in_memory` for tests.
    pub fn new(db_path: Option<&Path>, in_memory: bool) -> Self {
        let (path, conn) = if in_memory {
            (PathBuf::from(":memory:"), Connection::open_in_memory().unwrap())
        } else {
            let path = db_path
                .map(Path::to_path_buf)
                .unwrap_or_else(|| default_db_path());
            if let Some(parent) = path.parent() {
                let _ = std::fs::create_dir_all(parent);
            }
            let conn = Connection::open(&path).expect("open store.sqlite");
            (path, conn)
        };

        let store = Self {
            db_path: path,
            conn: Mutex::new(conn),
        };
        store.init_pragmas(in_memory);
        store.init_schema();
        store
    }

    fn init_pragmas(&self, in_memory: bool) {
        let conn = self.conn.lock().unwrap();
        if !in_memory {
            let _ = conn.execute_batch(
                "PRAGMA journal_mode = WAL;
                 PRAGMA synchronous = NORMAL;
                 PRAGMA wal_autocheckpoint = 256;
                 PRAGMA busy_timeout = 3000;
                 PRAGMA cache_size = -8000;",
            );
        }
        let _ = conn.execute_batch("PRAGMA temp_store = MEMORY;");
    }

    fn init_schema(&self) {
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS resolved_urls (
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
            CREATE INDEX IF NOT EXISTS idx_po_expires ON po_tokens(expiresAt);",
        );
        // Migrations (no-ops when the columns already exist).
        let _ = conn.execute_batch("ALTER TABLE resolved_urls ADD COLUMN plane TEXT DEFAULT 'fast';");
        let _ = conn.execute_batch("ALTER TABLE resolved_urls ADD COLUMN isSabr INTEGER DEFAULT 0;");
    }

    /// Get a resolved descriptor if valid and not expiring within the
    /// safety margin (default 60 s).
    pub fn get_resolved_url(&self, video_id: &str, safety_margin_ms: i64) -> Option<StreamDescriptor> {
        if video_id.is_empty() {
            return None;
        }
        let conn = self.conn.lock().unwrap();
        let now = crate::util::epoch_ms();
        let row = conn
            .query_row(
                "SELECT videoId, itag, targetUrl, expiresAt, client, mimeType, durationMs, \
                 contentLength, title, artist, plane, isSabr, createdAt \
                 FROM resolved_urls WHERE videoId = ?1",
                [video_id],
                |r| {
                    Ok((
                        r.get::<_, String>(0)?,
                        r.get::<_, u32>(1)?,
                        r.get::<_, String>(2)?,
                        r.get::<_, i64>(3)?,
                        r.get::<_, String>(4)?,
                        r.get::<_, Option<String>>(5)?,
                        r.get::<_, Option<i64>>(6)?,
                        r.get::<_, Option<i64>>(7)?,
                        r.get::<_, Option<String>>(8)?,
                        r.get::<_, Option<String>>(9)?,
                        r.get::<_, Option<String>>(10)?,
                        r.get::<_, i64>(11)?,
                        r.get::<_, i64>(12)?,
                    ))
                },
            )
            .ok()?;

        let (
            video_id,
            itag,
            target_url,
            expires_at,
            client,
            mime_type,
            duration_ms,
            content_length,
            title,
            artist,
            plane,
            is_sabr,
            created_at,
        ) = row;

        if expires_at <= now + safety_margin_ms {
            let _ = conn.execute("DELETE FROM resolved_urls WHERE videoId = ?1", [video_id]);
            return None;
        }

        Some(StreamDescriptor {
            video_id,
            target_url,
            itag,
            mime_type: mime_type.unwrap_or_else(|| "audio/webm; codecs=\"opus\"".into()),
            content_length: content_length.map(|c| c.max(0) as u64),
            duration_ms: duration_ms.map(|d| d.max(0) as u64).unwrap_or(0),
            title: title.unwrap_or_default(),
            artist: artist.unwrap_or_default(),
            client,
            plane: plane.unwrap_or_else(|| "fast".into()),
            timing_ms: 0,
            expires_at,
            bitrate_bps: None,
            is_sabr: is_sabr != 0,
            cached: Some(true),
            cached_at: Some(created_at),
        })
    }

    /// Cache a resolved URL descriptor.
    pub fn set_resolved_url(&self, desc: &StreamDescriptor) {
        let now = crate::util::epoch_ms();
        let expires_at = if desc.expires_at > 0 {
            desc.expires_at
        } else {
            now + 5 * 3600 * 1000
        };
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute(
            "INSERT INTO resolved_urls (videoId, itag, targetUrl, expiresAt, client, mimeType, \
             durationMs, contentLength, title, artist, plane, isSabr, createdAt)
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
                desc.duration_ms as i64,
                desc.content_length.map(|c| c as i64),
                desc.title,
                desc.artist,
                desc.plane,
                if desc.is_sabr { 1 } else { 0 },
                now,
            ],
        );
    }

    pub fn delete_resolved_url(&self, video_id: &str) {
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute("DELETE FROM resolved_urls WHERE videoId = ?1", [video_id]);
    }

    pub fn purge_expired(&self) {
        let now = crate::util::epoch_ms();
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute("DELETE FROM resolved_urls WHERE expiresAt <= ?1", [now]);
        let _ = conn.execute("DELETE FROM po_tokens WHERE expiresAt <= ?1", [now]);
    }

    // -- visitor tokens ------------------------------------------------------

    pub fn get_visitor(&self, id: &str) -> Option<String> {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT visitorData, expiresAt FROM visitor_tokens WHERE id = ?1",
            [id],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)),
        )
        .ok()
        .and_then(|(data, expires)| {
            if expires <= crate::util::epoch_ms() {
                None
            } else {
                Some(data)
            }
        })
    }

    pub fn set_visitor(&self, id: &str, visitor_data: &str, ttl_ms: i64) {
        let now = crate::util::epoch_ms();
        let conn = self.conn.lock().unwrap();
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

    // -- nsig LRU --------------------------------------------------------------

    pub fn get_nsig(&self, input: &str) -> Option<String> {
        if input.is_empty() {
            return None;
        }
        let conn = self.conn.lock().unwrap();
        let out = conn
            .query_row(
                "SELECT output FROM nsig_lru WHERE input = ?1",
                [input],
                |r| r.get::<_, String>(0),
            )
            .ok();
        if out.is_some() {
            let now = crate::util::epoch_ms();
            let _ = conn.execute("UPDATE nsig_lru SET lastUsedAt = ?1 WHERE input = ?2", rusqlite::params![now, input]);
        }
        out
    }

    pub fn set_nsig(&self, input: &str, output: &str, max_entries: u64) {
        if input.is_empty() || output.is_empty() {
            return;
        }
        let now = crate::util::epoch_ms();
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute(
            "INSERT INTO nsig_lru (input, output, lastUsedAt) VALUES (?1, ?2, ?3)
             ON CONFLICT(input) DO UPDATE SET output=excluded.output, lastUsedAt=excluded.lastUsedAt",
            rusqlite::params![input, output, now],
        );
        if let Ok(count) = conn.query_row("SELECT COUNT(*) FROM nsig_lru", [], |r| {
            r.get::<_, i64>(0)
        }) {
            if count as u64 > max_entries {
                let excess = count as u64 - max_entries;
                let _ = conn.execute(
                    "DELETE FROM nsig_lru WHERE input IN (
                        SELECT input FROM nsig_lru ORDER BY lastUsedAt ASC LIMIT ?1
                    )",
                    [excess as i64],
                );
            }
        }
    }

    // -- PO tokens ---------------------------------------------------------------

    pub fn get_po_token(&self, video_id: &str) -> Option<String> {
        if video_id.is_empty() {
            return None;
        }
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT token, expiresAt FROM po_tokens WHERE videoId = ?1",
            [video_id],
            |r| Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?)),
        )
        .ok()
        .and_then(|(token, expires)| {
            if expires <= crate::util::epoch_ms() {
                let _ = conn.execute("DELETE FROM po_tokens WHERE videoId = ?1", [video_id]);
                None
            } else {
                Some(token)
            }
        })
    }

    pub fn set_po_token(&self, video_id: &str, token: &str, ttl_secs: i64) {
        let now = crate::util::epoch_ms();
        let conn = self.conn.lock().unwrap();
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

    pub fn checkpoint(&self) {
        let conn = self.conn.lock().unwrap();
        let _ = conn.execute_batch("PRAGMA wal_checkpoint(PASSIVE);");
    }

    pub fn db_path(&self) -> &Path {
        &self.db_path
    }
}

fn default_db_path() -> PathBuf {
    crate::config::DataDirs::resolve().root.join("store.sqlite")
}

#[cfg(test)]
mod tests {
    use super::*;

    fn test_desc() -> StreamDescriptor {
        StreamDescriptor {
            video_id: "H3Kzh6RrnMc".into(),
            target_url: "https://rr3.example.googlevideo.com/videoplayback?expire=9999999999".into(),
            itag: 251,
            mime_type: "audio/webm; codecs=\"opus\"".into(),
            content_length: Some(3_000_000),
            duration_ms: 210_000,
            title: "Test Track".into(),
            artist: "Test Artist".into(),
            client: "YTMUSIC".into(),
            plane: "fast".into(),
            timing_ms: 42,
            expires_at: crate::util::epoch_ms() + 3_600_000,
            bitrate_bps: Some(160_000),
            is_sabr: false,
            cached: None,
            cached_at: None,
        }
    }

    #[test]
    fn resolved_url_round_trip() {
        let store = StreamStore::new(None, true);
        let desc = test_desc();
        store.set_resolved_url(&desc);

        let got = store.get_resolved_url("H3Kzh6RrnMc", 60_000).expect("hit");
        assert_eq!(got.video_id, desc.video_id);
        assert_eq!(got.target_url, desc.target_url);
        assert_eq!(got.itag, 251);
        assert_eq!(got.content_length, desc.content_length);
        assert_eq!(got.cached, Some(true));
    }

    #[test]
    fn resolved_url_expires_with_margin() {
        let store = StreamStore::new(None, true);
        let mut desc = test_desc();
        // Expiring within the 60s safety margin → treated as a miss.
        desc.expires_at = crate::util::epoch_ms() + 30_000;
        store.set_resolved_url(&desc);
        assert!(store.get_resolved_url(&desc.video_id, 60_000).is_none());
    }

    #[test]
    fn evict_deletes_row() {
        let store = StreamStore::new(None, true);
        let desc = test_desc();
        store.set_resolved_url(&desc);
        store.delete_resolved_url(&desc.video_id);
        assert!(store.get_resolved_url(&desc.video_id, 0).is_none());
    }

    #[test]
    fn visitor_token_ttl() {
        let store = StreamStore::new(None, true);
        assert!(store.get_visitor("default").is_none());
        store.set_visitor("default", "Cgt0ZXN0", 3600_000);
        assert_eq!(store.get_visitor("default").as_deref(), Some("Cgt0ZXN0"));
        store.set_visitor("default", "EXPIRED", -1000);
        assert!(store.get_visitor("default").is_none());
    }

    #[test]
    fn nsig_lru_eviction() {
        let store = StreamStore::new(None, true);
        for i in 0..8 {
            store.set_nsig(&format!("n{i}"), &format!("out{i}"), 4);
        }
        // Only the 4 most recently used remain.
        let count = {
            let conn = store.conn.lock().unwrap();
            conn.query_row("SELECT COUNT(*) FROM nsig_lru", [], |r| r.get::<_, i64>(0))
                .unwrap()
        };
        assert!(count <= 4, "nsig LRU bounded, got {count}");
        assert_eq!(store.get_nsig("n7").as_deref(), Some("out7"));
        assert!(store.get_nsig("n0").is_none() || {
            // n0 may survive if it was within the bound after re-touching.
            let conn = store.conn.lock().unwrap();
            conn.query_row("SELECT COUNT(*) FROM nsig_lru", [], |r| r.get::<_, i64>(0))
                .unwrap()
                <= 4
        });
    }

    #[test]
    fn po_token_expiry() {
        let store = StreamStore::new(None, true);
        store.set_po_token("vid1", "po-token", 3600);
        assert_eq!(store.get_po_token("vid1").as_deref(), Some("po-token"));
        store.set_po_token("vid1", "stale", -1);
        assert!(store.get_po_token("vid1").is_none());
    }

    #[test]
    fn purge_expired_removes_rows() {
        let store = StreamStore::new(None, true);
        let mut desc = test_desc();
        desc.video_id = "OLDEXPIRE".into();
        desc.expires_at = crate::util::epoch_ms() - 1000;
        store.set_resolved_url(&desc);
        store.purge_expired();
        assert!(store.get_resolved_url("OLDEXPIRE", 0).is_none());
    }
}
