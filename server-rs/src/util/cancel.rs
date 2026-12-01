//! Cancellation token built on `tokio::sync::watch` (no lost wakeups).
//! Replaces the Node `AbortController`/`AbortSignal` pairs used across the
//! stream data plane (admission queue aborts, coalescer refcount aborts,
//! prefetch jobs, suggestion pre-warm).

use std::sync::Arc;
use std::time::Duration;

use tokio::sync::watch;

#[derive(Clone)]
pub struct CancelToken {
    tx: Arc<watch::Sender<bool>>,
}

impl Default for CancelToken {
    fn default() -> Self {
        Self::new()
    }
}

impl CancelToken {
    pub fn new() -> Self {
        let (tx, _rx) = watch::channel(false);
        Self { tx: Arc::new(tx) }
    }

    /// Cancel the token. Idempotent.
    pub fn cancel(&self) {
        let _ = self.tx.send(true);
    }

    pub fn is_cancelled(&self) -> bool {
        *self.tx.borrow()
    }

    /// Resolves once the token is cancelled.
    pub async fn cancelled(&self) {
        let mut rx = self.tx.subscribe();
        if *rx.borrow() {
            return;
        }
        loop {
            if rx.changed().await.is_err() {
                // Sender dropped without cancelling: treat as cancelled to
                // avoid hanging forever.
                return;
            }
            if *rx.borrow() {
                return;
            }
        }
    }

    /// Resolves once the token is cancelled or the timeout elapses.
    /// Returns true if cancelled, false on timeout.
    pub async fn cancelled_or_timeout(&self, timeout: Duration) -> bool {
        tokio::select! {
            _ = self.cancelled() => true,
            _ = tokio::time::sleep(timeout) => false,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn cancel_wakes_waiter() {
        let tok = CancelToken::new();
        let tok2 = tok.clone();
        let handle = tokio::spawn(async move {
            tok2.cancelled().await;
            1
        });
        assert!(!tok.is_cancelled());
        tokio::time::sleep(Duration::from_millis(20)).await;
        tok.cancel();
        assert!(tok.is_cancelled());
        assert_eq!(handle.await.unwrap(), 1);
    }

    #[tokio::test]
    async fn pre_cancelled_resolves_immediately() {
        let tok = CancelToken::new();
        tok.cancel();
        tok.cancelled().await;
        assert!(tok.is_cancelled());
    }

    #[tokio::test]
    async fn timeout_variant() {
        let tok = CancelToken::new();
        let cancelled = tok
            .cancelled_or_timeout(Duration::from_millis(20))
            .await;
        assert!(!cancelled);
    }
}
