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
//!
//! `deno_core`'s JsRuntime is `!Send`, so the v8 runtime lives on a
//! dedicated OS thread with its own single-threaded tokio runtime and
//! is driven through an mpsc request channel — `AttestClient` itself
//! stays `Send + Sync`.

#![cfg(feature = "botguard")]

use std::path::PathBuf;
use std::sync::Arc;

use rustypipe_botguard::Botguard;

use crate::stream::store::StreamStore;

/// Default PO-token TTL (Node: 6 h = 21600 s).
const PO_TOKEN_TTL_SECS: i64 = 21_600;

type MintRequest = (String, tokio::sync::oneshot::Sender<Result<String, String>>);

pub struct AttestClient {
    tx: std::sync::mpsc::Sender<MintRequest>,
    store: Arc<StreamStore>,
}

impl AttestClient {
    /// Initialize the botguard runtime on a dedicated thread (fetches +
    /// solves the challenge). Snapshot persistence under `data_dir`
    /// avoids re-solving on boot.
    pub async fn init(store: Arc<StreamStore>, data_dir: PathBuf) -> Result<Arc<Self>, String> {
        let snapshot = data_dir.join("botguard-snapshot.bin");
        let (tx, rx) = std::sync::mpsc::channel::<MintRequest>();

        // Probe the runtime once so init failures surface to the caller.
        let (init_tx, init_rx) = tokio::sync::oneshot::channel::<Result<(), String>>();
        let init_tx = std::sync::Mutex::new(Some(init_tx));
        std::thread::Builder::new()
            .name("botguard-v8".to_string())
            .spawn(move || {
                let rt = match tokio::runtime::Builder::new_current_thread()
                    .enable_all()
                    .build()
                {
                    Ok(rt) => rt,
                    Err(e) => {
                        if let Some(tx) = init_tx.lock().unwrap().take() {
                            let _ = tx.send(Err(format!("runtime: {e}")));
                        }
                        return;
                    }
                };
                rt.block_on(async move {
                    let mut botguard = match Botguard::builder()
                        .snapshot_path(&snapshot)
                        .init()
                        .await
                    {
                        Ok(bg) => bg,
                        Err(e) => {
                            if let Some(tx) = init_tx.lock().unwrap().take() {
                                let _ = tx.send(Err(format!("botguard init: {e}")));
                            }
                            return;
                        }
                    };
                    if let Some(tx) = init_tx.lock().unwrap().take() {
                        let _ = tx.send(Ok(()));
                    }
                    // Mint loop: one v8 runtime, serialized requests.
                    while let Ok((ident, responder)) = rx.recv() {
                        match botguard.mint_token(&ident).await {
                            Ok(token) => {
                                let _ = responder.send(Ok(token));
                            }
                            Err(e) => {
                                let _ = responder.send(Err(e.to_string()));
                            }
                        }
                    }
                });
            })
            .map_err(|e| e.to_string())?;

        init_rx
            .await
            .map_err(|_| "botguard thread dropped".to_string())??;

        Ok(Arc::new(Self { tx, store }))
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
        let (tx, rx) = tokio::sync::oneshot::channel();
        self.tx
            .send((video_id.to_string(), tx))
            .map_err(|_| "botguard thread exited".to_string())?;
        let token = rx
            .await
            .map_err(|_| "botguard responder dropped".to_string())??;
        self.store.set_po_token(video_id, &token, PO_TOKEN_TTL_SECS);
        Ok((token, PO_TOKEN_TTL_SECS))
    }

    /// Telemetry for `/api/health`.
    pub fn status(&self) -> serde_json::Value {
        serde_json::json!({
            "enabled": true,
            "runtime": "rustypipe-botguard 0.1.2 (v8, dedicated thread)",
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ttl_matches_node() {
        assert_eq!(PO_TOKEN_TTL_SECS, 21_600);
    }
}
