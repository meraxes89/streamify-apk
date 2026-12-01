//! Integration tests for the L1 sparse block cache + L2 coalescer data
//! plane against a local mock upstream (no YouTube access required).

use std::sync::Arc;
use std::time::Duration;

use axum::http::{header, StatusCode};
use bytes::Bytes;
use futures::StreamExt;
use server_rs::stream::admission::{AsyncAdmission, Priority};
use server_rs::stream::cache::SparseBlockCache;
use server_rs::stream::coalescer::StreamCoalescer;
use server_rs::stream::{BLOCK_PRESENT, BLOCK_SIZE, StreamDescriptor};
use tokio_util::sync::CancellationToken;

/// Mock upstream serving a fixed payload with Range support.
async fn start_mock_upstream(data: Bytes) -> std::net::SocketAddr {
    use axum::response::{IntoResponse, Response};
    use std::sync::Arc;

    #[derive(Clone)]
    struct MockState {
        data: Arc<Bytes>,
    }

    async fn videoplayback(
        axum::extract::State(state): axum::extract::State<MockState>,
        headers: axum::http::HeaderMap,
    ) -> Response {
        let data = state.data;
        let len = data.len() as u64;
        let range = headers
            .get(header::RANGE)
            .and_then(|v| v.to_str().ok())
            .and_then(|r| r.strip_prefix("bytes="))
            .and_then(|r| r.split_once('-'));
        let (start, end) = match range {
            Some((s, e)) => (
                s.parse::<u64>().unwrap_or(0),
                e.parse::<u64>()
                    .unwrap_or(len.saturating_sub(1))
                    .min(len.saturating_sub(1)),
            ),
            None => (0, len.saturating_sub(1)),
        };
        let slice = data.slice(start as usize..(end + 1) as usize);
        let content_range = format!("bytes {start}-{end}/{len}");
        let content_length = format!("{}", slice.len());
        let mut response = (StatusCode::PARTIAL_CONTENT, slice).into_response();
        let headers_mut = response.headers_mut();
        let _ = headers_mut.insert(
            header::CONTENT_TYPE,
            header::HeaderValue::from_static("audio/webm; codecs=\"opus\""),
        );
        let _ = headers_mut.insert(
            header::CONTENT_RANGE,
            header::HeaderValue::from_str(&content_range).unwrap(),
        );
        let _ = headers_mut.insert(
            header::CONTENT_LENGTH,
            header::HeaderValue::from_str(&content_length).unwrap(),
        );
        response
    }

    let app = axum::Router::new()
        .route("/videoplayback", axum::routing::get(videoplayback))
        .with_state(MockState {
            data: Arc::new(data),
        });
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let addr = listener.local_addr().unwrap();
    tokio::spawn(async move {
        axum::serve(listener, app).await.unwrap();
    });
    addr
}

fn payload(size: usize) -> Bytes {
    let mut v = Vec::with_capacity(size);
    let mut x: u64 = 0x1234_5678_9abc_def0;
    for _ in 0..size {
        x = x.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        v.push((x >> 56) as u8);
    }
    Bytes::from(v)
}

fn descriptor_for(url: &str, content_length: Option<u64>) -> StreamDescriptor {
    StreamDescriptor {
        video_id: "integVideo01".to_string(),
        target_url: url.to_string(),
        itag: 251,
        mime_type: "audio/webm; codecs=\"opus\"".to_string(),
        content_length,
        duration_ms: 180_000,
        title: "Integration".into(),
        artist: "Test".into(),
        client: "YTMUSIC".into(),
        plane: "fast".into(),
        timing_ms: 5,
        expires_at: server_rs::util::epoch_ms() + 3_600_000,
        bitrate_bps: Some(160_000),
        is_sabr: false,
        cached: None,
        cached_at: None,
    }
}

async fn collect<S>(stream: S) -> Bytes
where
    S: futures::Stream<Item = std::io::Result<Bytes>>,
{
    let mut out = bytes::BytesMut::new();
    let mut stream = Box::pin(stream);
    while let Some(chunk) = stream.next().await {
        out.extend_from_slice(&chunk.expect("chunk"));
    }
    out.freeze()
}

#[tokio::test]
async fn cache_fetches_and_serves_ranges() {
    let data = payload(BLOCK_SIZE as usize * 4); // 4 blocks
    let upstream = start_mock_upstream(data.clone()).await;
    let desc = descriptor_for(&format!("http://{upstream}/videoplayback"), Some(data.len() as u64));

    let tmp = tempfile::tempdir().unwrap();
    let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);

    // Read the first 1000 bytes through the full pipeline (miss → fetch).
    let stream = cache.create_range_stream(&desc, 0, Some(999), CancellationToken::new());
    let got = collect(stream).await;
    assert_eq!(&got[..], &data[..1000]);

    // Read a range in the second block.
    let stream = cache.create_range_stream(
        &desc,
        BLOCK_SIZE + 5,
        Some(BLOCK_SIZE + 10),
        CancellationToken::new(),
    );
    let got = collect(stream).await;
    assert_eq!(&got[..], &data[BLOCK_SIZE as usize + 5..BLOCK_SIZE as usize + 11]);

    // Give the debounced index save a moment, then verify block states.
    tokio::time::sleep(Duration::from_millis(150)).await;
    let entry = cache.get_entry(&desc);
    assert_eq!(entry.block_state(0), BLOCK_PRESENT);
    assert_eq!(entry.block_state(1), BLOCK_PRESENT);
}

#[tokio::test]
async fn cache_hit_requires_no_upstream_fetch() {
    let data = payload(BLOCK_SIZE as usize * 2);
    let upstream = start_mock_upstream(data.clone()).await;
    let desc = descriptor_for(&format!("http://{upstream}/videoplayback"), Some(data.len() as u64));

    let tmp = tempfile::tempdir().unwrap();
    let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);

    // Warm block 0 via warmBlock (stage-2 prefetch semantics: exactly 256 KiB).
    let warm = cache
        .warm_block(&desc, 0, &CancellationToken::new())
        .await
        .expect("warm");
    assert_eq!(warm.status, "warmed");
    assert_eq!(warm.bytes_warmed, BLOCK_SIZE);

    // Now the range must be a cache hit.
    assert!(cache.has_range(&desc.video_id, desc.itag, 0, Some(BLOCK_SIZE - 1)));
    // And warmBlock reports already_cached.
    let warm = cache
        .warm_block(&desc, 0, &CancellationToken::new())
        .await
        .expect("warm");
    assert_eq!(warm.status, "already_cached");

    // readDirect serves <= 256 KiB synchronously.
    let buf = cache.read_direct(&desc, 0, 1024).await.expect("read direct");
    assert_eq!(&buf[..], &data[..1024]);
}

#[tokio::test]
async fn coalescer_deduplicates_concurrent_cold_misses() {
    let data = payload(BLOCK_SIZE as usize * 4);
    let upstream = start_mock_upstream(data.clone()).await;
    let desc = descriptor_for(&format!("http://{upstream}/videoplayback"), Some(data.len() as u64));

    let tmp = tempfile::tempdir().unwrap();
    let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);
    let admission = Arc::new(AsyncAdmission::new(8, 4));
    let coalescer = StreamCoalescer::new(cache.clone(), admission.clone());

    let tok = CancellationToken::new();
    // Three concurrent joins for the same start block: 1 leader + 2 followers.
    let h1 = coalescer.join(&desc, 0, Priority::Playback, "10.0.0.1", &tok);
    let h2 = coalescer.join(&desc, 0, Priority::Seek, "10.0.0.2", &tok);
    let h3 = coalescer.join(&desc, 0, Priority::Prefetch, "10.0.0.3", &tok);

    h1.ready().await.expect("leader ready");
    h2.ready().await.expect("follower ready");
    h3.ready().await.expect("follower ready");

    let metrics = coalescer.get_metrics();
    assert_eq!(metrics.total_leaders, 1, "exactly one upstream leader");
    assert_eq!(metrics.total_followers, 2);

    // The first block is now in the cache (fetch window runs 4 blocks).
    for _ in 0..100 {
        if cache.has_range(&desc.video_id, desc.itag, 0, Some(BLOCK_SIZE - 1)) {
            break;
        }
        tokio::time::sleep(Duration::from_millis(20)).await;
    }
    assert!(
        cache.has_range(&desc.video_id, desc.itag, 0, Some(BLOCK_SIZE - 1)),
        "block 0 landed in cache"
    );
}

#[tokio::test]
async fn full_stream_serves_all_bytes() {
    let data = payload(BLOCK_SIZE as usize * 2 + 12345);
    let upstream = start_mock_upstream(data.clone()).await;
    let desc = descriptor_for(&format!("http://{upstream}/videoplayback"), Some(data.len() as u64));

    let tmp = tempfile::tempdir().unwrap();
    let cache = SparseBlockCache::new(tmp.path().to_path_buf(), 512);

    let stream = cache.create_range_stream(
        &desc,
        0,
        Some(data.len() as u64 - 1),
        CancellationToken::new(),
    );
    let got = collect(stream).await;
    assert_eq!(got.len(), data.len());
    assert_eq!(&got[..], &data[..]);
}

#[tokio::test]
async fn admission_metrics_shape() {
    let admission = AsyncAdmission::new(24, 4);
    let tok = CancellationToken::new();
    let _p = admission
        .acquire("1.2.3.4", Priority::Playback, &tok)
        .await
        .unwrap();
    let m = admission.get_metrics();
    assert_eq!(m.global_active, 1);
    assert_eq!(m.global_max, 24);
    assert_eq!(m.max_queue, 64);
    assert_eq!(m.total_admitted, 1);
}
