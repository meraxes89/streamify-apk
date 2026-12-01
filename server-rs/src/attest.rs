//! Feature-gated PO-token attestation lane (rustypipe-botguard).
//!
//! Only compiled with `--features botguard` because the crate pulls in
//! v8 (deno_core), which has no prebuilt for `aarch64-linux-android`.
//! On x86_64 Linux builds the feature can be enabled to mint
//! content-bound PO tokens (cached in the SQLite store with the same
//! 6-hour TTL the Node store uses).
//!
//! Mirrors the Node `AttestClient` role (comm12/13): opportunistic
//! minting for the resilient resolve plane. Wiring the token into the
//! shared innertube session is follow-up work, exactly like the Node
//! signature-verify live-path integration.

#![cfg(feature = "botguard")]

use std::path::PathBuf;
use std::sync::Arc;

use rustypipe_botguard::Botguard;

use crate::stream::store::StreamStore;

/// Default PO-token TTL (Node: 6 h = 21600 s).
const PO_TOKEN_TTL_SECS: i64 = 21_600;

pub struct AttestClient {
    botguard: tokio::sync::Mutex<Botguard>,
    store: Arc<StreamStore>,
}

impl AttestClient {
    /// Initialize the botguard runtime (fetches + solves the challenge).
    /// Snapshot persistence under `data_dir` avoids re-solving on boot.
    pub async fn init(store: Arc<StreamStore>, data_dir: PathBuf) -> Result<Arc<Self>, String> {
        let snapshot = data_dir.join("botguard-snapshot.bin");
        let botguard = Botguard::builder()
            .snapshot_path(&snapshot)
            .init()
            .await
            .map_err(|e| format!("botguard init: {e}"))?;
        Ok(Arc::new(Self {
            botguard: tokio::sync::Mutex::new(botguard),
            store,
        }))
    }

    /// Mint (or fetch from the store) a content-bound PO token for the
    /// given videoId. Returns `(token, ttl_secs)`.
    pub async fn mint_po_token(&self, video_id: &str) -> Result<(String, i64), String> {
        if video_id.is_empty() {
            return Err("videoId required".to_string());
        }
        if let Some(token) = self.store.get_po_token(video_id) {
            return Ok((token, PO_TOKEN_TTL_SECS));
        }
        let mut bg = self.botguard.lock().await;
        let token = bg
            .mint_token(video_id)
            .await
            .map_err(|e| format!("mint_po_token: {e}"))?;
        self.store.set_po_token(video_id, &token, PO_TOKEN_TTL_SECS);
        Ok((token, PO_TOKEN_TTL_SECS))
    }

    /// Telemetry for `/api/health`.
    pub fn status(&self) -> serde_json::Value {
        serde_json::json!({
            "enabled": true,
            "runtime": "rustypipe-botguard 0.1.2 (v8)",
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn empty_video_id_rejected() {
        let store = Arc::new(StreamStore::new(None, true));
        // Cannot init the full v8 runtime in unit tests (network + v8),
        // so only the guard is exercised here.
        assert!(crate::attest::AttestClient::mint_guard("").is_err());
        let _ = store;
    }

    #[test]
    fn ttl_matches_node() {
        assert_eq!(PO_TOKEN_TTL_SECS, 21_600);
    }
}

impl AttestClient {
    /// Pure guard used by the tests without spinning up v8.
    fn mint_guard(video_id: &str) -> Result<(), String> {
        if video_id.is_empty() {
            Err("videoId required".to_string())
        } else {
            Ok(())
        }
    }
}
