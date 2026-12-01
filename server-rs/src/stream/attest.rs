//! AttestClient: platform-invariant PO-token minter backed by `yt-media`
//! and `yt-js` (`QuickJsSandbox`). Never compiled away via `#[cfg]`.

use std::sync::Arc;

use yt_js::QuickJsSandbox;
use yt_media::AttestService;

pub struct MintedToken {
    pub token: String,
    pub ttl_secs: i64,
}

pub struct AttestClient {
    service: AttestService,
}

impl AttestClient {
    pub fn new(_data_dir: &std::path::Path) -> Arc<Self> {
        let sandbox = Arc::new(QuickJsSandbox::default());
        Self::with_sandbox(sandbox)
    }

    pub fn with_sandbox(sandbox: Arc<QuickJsSandbox>) -> Arc<Self> {
        let service = AttestService::new(sandbox).expect("attest transport init");
        Arc::new(Self { service })
    }

    pub async fn mint_po_token(&self, ident: &str) -> Result<MintedToken, String> {
        let ua = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:134.0) Gecko/20100101 Firefox/134.0";
        let minted = self.service.mint_po_token(ident, ua).await?;
        Ok(MintedToken {
            token: minted.token,
            ttl_secs: minted.ttl_secs,
        })
    }

    pub fn close(&self) {}
}
