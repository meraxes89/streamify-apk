//! Single-flight request coalescer. 1:1 port of `server/src/lib/single-flight.js`.
//! Duplicate concurrent calls for the same key share a single execution and
//! the in-flight entry is removed once the shared execution completes, so
//! later callers re-execute (stale-result free).

use std::collections::HashMap;
use std::future::Future;
use std::pin::Pin;
use std::sync::{Arc, Mutex};

use futures::future::Shared;
use futures::FutureExt;

type BoxedFuture<T> = Pin<Box<dyn Future<Output = Arc<T>> + Send>>;
type SharedBoxed<T> = Shared<BoxedFuture<T>>;

#[derive(Default)]
pub struct SingleFlight<T> {
    inner: Arc<Mutex<HashMap<String, SharedBoxed<T>>>>,
}

impl<T> Clone for SingleFlight<T> {
    fn clone(&self) -> Self {
        Self {
            inner: self.inner.clone(),
        }
    }
}

impl<T> SingleFlight<T>
where
    T: Send + Sync + 'static,
{
    /// Execute an async function, coalescing duplicate concurrent calls.
    /// All concurrent callers receive the same `Arc<T>` result.
    pub async fn do_call<F, Fut>(&self, key: impl Into<String>, f: F) -> Arc<T>
    where
        F: FnOnce() -> Fut + Send + 'static,
        Fut: Future<Output = T> + Send + 'static,
    {
        let key = key.into();
        let shared = {
            let mut map = self.inner.lock().unwrap_or_else(|e| e.into_inner());
            if let Some(existing) = map.get(&key) {
                existing.clone()
            } else {
                let inner = self.inner.clone();
                let key_for_cleanup = key.clone();
                let fut: BoxedFuture<T> = Box::pin(async move {
                    let value = Arc::new(f().await);
                    // Remove the completed entry so future callers re-execute
                    // (mirrors the `finally` in the Node SingleFlight).
                    let mut map = inner.lock().unwrap_or_else(|e| e.into_inner());
                    map.remove(&key_for_cleanup);
                    value
                });
                let shared = fut.shared();
                map.insert(key, shared.clone());
                shared
            }
        };
        shared.await
    }

    pub fn size(&self) -> usize {
        self.inner
            .lock()
            .unwrap_or_else(|e| e.into_inner())
            .len()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::Duration;

    #[tokio::test]
    async fn coalesces_duplicate_concurrent_calls() {
        let sf: SingleFlight<u32> = SingleFlight::default();
        let sf2 = sf.clone();
        let executed = Arc::new(Mutex::new(0u32));
        let ex1 = executed.clone();
        let ex2 = executed.clone();

        let a = sf.do_call("k", move || {
            let ex = ex1;
            async move {
                tokio::time::sleep(Duration::from_millis(50)).await;
                *ex.lock().unwrap() += 1;
                42
            }
        });
        let b = sf2.do_call("k", move || {
            let _ = ex2;
            async { 43 }
        });
        let (ra, rb) = tokio::join!(a, b);
        assert_eq!(*ra, 42);
        assert_eq!(*rb, 42);
        assert_eq!(*executed.lock().unwrap(), 1);
    }

    #[tokio::test]
    async fn removes_entry_after_completion() {
        let sf: SingleFlight<u32> = SingleFlight::default();
        let v = sf.do_call("k", || async { 7 }).await;
        assert_eq!(*v, 7);
        assert_eq!(sf.size(), 0);
        let v2 = sf.do_call("k", || async { 8 }).await;
        assert_eq!(*v2, 8);
    }
}
