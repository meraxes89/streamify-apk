//! AttestClient: PO-token minter. On x86_64 Linux builds compiled with the
//! `botguard` cargo feature this uses `rustypipe-botguard` (deno_core/V8) to
//! run YouTube's Botguard challenges and mint content-bound PO tokens —
//! exactly the role of the Node `attest-client.js` worker. Without the
//! feature (Termux / aarch64-linux-android, where V8 has no prebuilts) the
//! minter is a graceful no-op: the resolver then proceeds without PO tokens,
//! mirroring how the Node server continues when the attest worker fails.

/// Minted PO token with its TTL.
pub struct MintedToken {
    pub token: String,
    pub ttl_secs: i64,
}

#[cfg(feature = "botguard")]
pub mod imp {
    use super::MintedToken;
    use std::path::PathBuf;
    use std::sync::Arc;
    use std::time::{SystemTime, UNIX_EPOCH};
    use tokio::sync::Mutex;

    pub struct AttestClient {
        bg: Mutex<Option<rustypipe_botguard::Botguard>>,
        snapshot_path: PathBuf,
    }

    impl AttestClient {
        pub fn new(data_dir: &std::path::Path) -> Arc<Self> {
            let snapshot_path = data_dir.join("bg_snapshot.bin");
            Arc::new(Self {
                bg: Mutex::new(None),
                snapshot_path,
            })
        }

        /// Mint a content-bound PO token for `ident` (videoId or visitor
        /// data). Mirrors `AttestClient.mintPoToken`.
        pub async fn mint_po_token(&self, ident: &str) -> Result<MintedToken, String> {
            let mut guard = self.bg.lock().await;
            if guard.is_none() {
                let bg = rustypipe_botguard::Botguard::builder()
                    .snapshot_path(&self.snapshot_path)
                    .init()
                    .await
                    .map_err(|e| format!("botguard init failed: {}", e))?;
                *guard = Some(bg);
            }
            let bg = guard.as_mut().ok_or("botguard unavailable")?;
            let token = bg
                .mint_token(ident)
                .await
                .map_err(|e| format!("mint_token failed: {}", e))?;
            let ttl_secs = {
                let now = SystemTime::now()
                    .duration_since(UNIX_EPOCH)
                    .map(|d| d.as_secs() as i64)
                    .unwrap_or(0);
                (bg.valid_until().unix_timestamp() - now).max(0)
            };
            Ok(MintedToken { token, ttl_secs })
        }

        pub fn close(&self) {}
    }
}

#[cfg(not(feature = "botguard"))]
pub mod imp {
    use super::MintedToken;
    use std::sync::Arc;

    /// No-op minter used when the `botguard` feature is disabled
    /// (aarch64-linux-android / Termux).
    pub struct AttestClient;

    impl AttestClient {
        pub fn new(_data_dir: &std::path::Path) -> Arc<Self> {
            Arc::new(Self)
        }

        pub async fn mint_po_token(&self, _ident: &str) -> Result<MintedToken, String> {
            Err("attest: botguard feature disabled on this target".to_string())
        }

        pub fn close(&self) {}
    }
}

pub use imp::AttestClient;

#[cfg(test)]
mod tests {
    #[cfg(not(feature = "botguard"))]
    #[tokio::test]
    async fn no_feature_is_graceful_noop() {
        let client = super::AttestClient::new(std::path::Path::new("/tmp"));
        let res = client.mint_po_token("someVid").await;
        assert!(res.is_err());
    }
}
