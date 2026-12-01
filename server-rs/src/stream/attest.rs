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
    use std::sync::Arc;
    use tokio::sync::{mpsc, oneshot};

    enum AttestCmd {
        Mint {
            ident: String,
            reply: oneshot::Sender<Result<(String, i64), String>>,
        },
    }

    /// PO-token minter isolated on a dedicated OS thread: the Botguard
    /// runtime (deno_core JsRuntime) is neither Send nor Sync, so it must
    /// never be stored in shared state. The thread owns its own current-
    /// thread tokio runtime and the Botguard instance; the client side is
    /// just a channel (Send + Sync).
    pub struct AttestClient {
        tx: mpsc::Sender<AttestCmd>,
    }

    impl AttestClient {
        pub fn new(_data_dir: &std::path::Path) -> Arc<Self> {
            let (tx, mut rx) = mpsc::channel::<AttestCmd>(16);
            std::thread::Builder::new()
                .name("streamify-botguard".to_string())
                .spawn(move || {
                    let rt = tokio::runtime::Builder::new_current_thread()
                        .enable_all()
                        .build()
                        .expect("botguard actor runtime");
                    rt.block_on(async move {
                        let mut bg: Option<rustypipe_botguard::Botguard> = None;
                        while let Some(cmd) = rx.recv().await {
                            match cmd {
                                AttestCmd::Mint { ident, reply } => {
                                    let res = attest_mint(&mut bg, &ident).await;
                                    let _ = reply.send(res);
                                }
                            }
                        }
                    });
                })
                .expect("spawn botguard actor thread");
            Arc::new(Self { tx })
        }

        /// Mint a content-bound PO token for `ident` (videoId or visitor
        /// data). Mirrors `AttestClient.mintPoToken`.
        pub async fn mint_po_token(&self, ident: &str) -> Result<MintedToken, String> {
            let (reply_tx, reply_rx) = oneshot::channel();
            self.tx
                .send(AttestCmd::Mint {
                    ident: ident.to_string(),
                    reply: reply_tx,
                })
                .await
                .map_err(|_| "botguard actor is gone".to_string())?;
            match reply_rx.await {
                Ok(Ok((token, ttl_secs))) => Ok(MintedToken { token, ttl_secs }),
                Ok(Err(err)) => Err(err),
                Err(_) => Err("botguard actor dropped the reply".to_string()),
            }
        }
    }

    async fn attest_mint(
        bg: &mut Option<rustypipe_botguard::Botguard>,
        ident: &str,
    ) -> Result<(String, i64), String> {
        if bg.is_none() {
            match rustypipe_botguard::Botguard::builder().init().await {
                Ok(b) => *bg = Some(b),
                Err(err) => return Err(format!("botguard init failed: {}", err)),
            }
        }
        let botguard = bg
            .as_mut()
            .ok_or_else(|| "botguard unavailable".to_string())?;
        let token = botguard
            .mint_token(ident)
            .await
            .map_err(|err| format!("mint_token failed: {}", err))?;
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        let ttl_secs = (botguard.valid_until().unix_timestamp() - now).max(0);
        Ok((token, ttl_secs))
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
