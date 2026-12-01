//! Watchdog instrumentation wrapper: records streamed bytes per watched
//! stream and unregisters on drop (client disconnect included).

use std::io;
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};

use bytes::Bytes;
use futures::{Stream, StreamExt};

use super::watchdog::StreamWatchdog;

pub struct StreamWatch<S> {
    inner: S,
    watchdog: Arc<StreamWatchdog>,
    stream_id: String,
}

impl<S> StreamWatch<S> {
    pub fn new(inner: S, watchdog: Arc<StreamWatchdog>, stream_id: String) -> Self {
        Self {
            inner,
            watchdog,
            stream_id,
        }
    }
}

impl<S> Drop for StreamWatch<S> {
    fn drop(&mut self) {
        self.watchdog.unwatch(&self.stream_id);
    }
}

impl<S> Stream for StreamWatch<S>
where
    S: Stream<Item = io::Result<Bytes>> + Unpin,
{
    type Item = io::Result<Bytes>;

    fn poll_next(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<Option<Self::Item>> {
        match self.inner.poll_next_unpin(cx) {
            Poll::Ready(Some(Ok(bytes))) => {
                self.watchdog
                    .record_bytes(&self.stream_id, bytes.len() as u64);
                Poll::Ready(Some(Ok(bytes)))
            }
            other => other,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn records_bytes_and_unregisters_on_drop() {
        let watchdog = Arc::new(StreamWatchdog::new(None));
        let src = futures::stream::iter(vec![
            Ok(Bytes::from_static(b"aaaa")),
            Ok(Bytes::from_static(b"bb")),
        ]);
        let watched = StreamWatch::new(src, watchdog.clone(), "sw1".to_string());
        watchdog.watch("sw1", "ANDROID", "vidW");

        let total: usize = futures::StreamExt::collect::<Vec<_>>(watched)
            .await
            .into_iter()
            .map(|c| c.unwrap().len())
            .sum();
        assert_eq!(total, 6);
        // Dropped: unwatched.
        assert!(watchdog.inner.streams.lock().unwrap().get("sw1").is_none());
    }
}
