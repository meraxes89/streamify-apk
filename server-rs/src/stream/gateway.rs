//! StreamGateway: the L0 request orchestrator. 1:1 port of
//! `server/src/slices/stream/gateway.js` `handleRequest`:
//!
//! 1. Resolve descriptor (single-flight inside the resolver).
//! 2. SABR branch (descriptor parity; 502 with a clear message — the UMP
//!    byte protocol is follow-up work, see ADR-017).
//! 3. Enforce `.googlevideo.com` upstream host (403 otherwise).
//! 4. HEAD: zero upstream work, instant reply.
//! 5. Range parsing (416 on unsatisfiable, 206 + Content-Range otherwise).
//! 6. L1 cache-hit: zero admission permits; <= 256 KiB served directly.
//! 7. L2/L3 coalescer + admission (503 + Retry-When saturated, 504 on
//!    timeout, silent return on client abort).
//! 8. L4 per-client independent range reader + watchdog + pacing for
//!    streams > 256 KiB.

use std::sync::Arc;
use std::time::Duration;

use axum::body::Body;
use axum::http::{header, HeaderValue, Request, Response, StatusCode};
use bytes::Bytes;

use crate::stream::admission::Priority;
use crate::stream::cache::SparseBlockCache;
use crate::stream::cache_entry::{BLOCK_PRESENT, BLOCK_SIZE};
use crate::stream::coalescer::StreamCoalescer;
use crate::stream::pacer::StreamPacer;
use crate::stream::range::{parse_range, RangeParseResult};
use crate::stream::reassembly::{ReadState, Reassembly};
use crate::stream::resolver::{Descriptor, StreamResolver};
use crate::stream::sabr::{SabrEngine, SabrStreamOptions};
use crate::stream::watchdog::StreamWatchdog;
use crate::util::{parse_query, CancelToken};

pub struct StreamGateway {
    pub resolver: Arc<StreamResolver>,
    pub cache: Arc<SparseBlockCache>,
    pub admission: Arc<crate::stream::admission::AsyncAdmission>,
    pub coalescer: Arc<StreamCoalescer>,
    pub pacer: Arc<StreamPacer>,
    pub watchdog: Arc<StreamWatchdog>,
    pub sabr_engine: Arc<SabrEngine>,
}

/// All inputs the gateway needs from an HTTP request.
#[derive(Clone)]
pub struct GatewayRequest {
    pub video_id: Option<String>,
    pub method: String,
    pub range_header: Option<String>,
    pub query_prefetch: Option<String>,
    pub x_purpose: Option<String>,
    pub x_forwarded_for: Option<String>,
    pub client_ip: String,
}

fn text_response(status: StatusCode, body: &str) -> Response<Body> {
    Response::builder()
        .status(status)
        .header(header::CONTENT_TYPE, "text/plain; charset=utf-8")
        .body(Body::from(body.to_string()))
        .expect("static response")
}

impl StreamGateway {
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        resolver: Arc<StreamResolver>,
        cache: Arc<SparseBlockCache>,
        admission: Arc<crate::stream::admission::AsyncAdmission>,
        coalescer: Arc<StreamCoalescer>,
        pacer: Arc<StreamPacer>,
        watchdog: Arc<StreamWatchdog>,
        sabr_engine: Arc<SabrEngine>,
    ) -> Arc<Self> {
        // Phase 1+2: on watchdog throttle detection, evict the cached URL
        // to trigger ladder escalation.
        let resolver2 = resolver.clone();
        let mut evictions = watchdog.subscribe();
        tokio::spawn(async move {
            while let Some(ev) = evictions.recv().await {
                resolver2.evict(&ev.video_id);
            }
        });
        let health = resolver.health_manager();
        watchdog.set_health_hook(move |client_name| {
            health.record_throttle(client_name);
        });

        Arc::new(Self {
            resolver,
            cache,
            admission,
            coalescer,
            pacer,
            watchdog,
            sabr_engine,
        })
    }

    /// Classifies request intent for priority admission:
    /// 0 playback, 1 seek, 2 segment, 3 prefetch.
    fn classify_intent(&self, req: &GatewayRequest, range_start: Option<u64>, url: &str) -> Priority {
        if req.x_purpose.as_deref() == Some("prefetch")
            || req.query_prefetch.as_deref() == Some("1")
        {
            return Priority::Prefetch;
        }
        if url.ends_with(".m4s") || url.contains("/segment/") {
            return Priority::Segment;
        }
        if let Some(start) = range_start {
            if start > 0 {
                return Priority::Seek;
            }
        }
        Priority::Playback
    }

    pub async fn handle_request(&self, req: GatewayRequest) -> Response<Body> {
        let video_id = match req.video_id.clone() {
            Some(v) if !v.is_empty() => v,
            _ => return text_response(StatusCode::BAD_REQUEST, "videoId required"),
        };

        let client_ip = req
            .x_forwarded_for
            .clone()
            .unwrap_or_else(|| req.client_ip.clone());

        // 1. Resolve descriptor (coalesced via single-flight in resolver).
        let desc = match self.resolver.resolve(&video_id).await {
            Ok(d) => d,
            Err(err) => {
                eprintln!("[gateway] resolve failed for {}: {}", video_id, err);
                return text_response(
                    StatusCode::BAD_GATEWAY,
                    &format!("Resolve error: {}", err),
                )
            }
        };

        // L4 SABR stream handling (UMP byte streaming).
        if desc.is_sabr {
            use futures::StreamExt;
            let abr_url = desc
                .server_abr_streaming_url
                .clone()
                .unwrap_or_else(|| desc.target_url.clone());
            let (client_name, client_version) = match desc.client.as_str() {
                "ANDROID" => (3, "21.26.364".to_string()),
                "IOS" => (5, "21.26.4".to_string()),
                "VISIONOS" => (101, "1.02".to_string()),
                "ANDROID_VR" => (28, "1.65.10".to_string()),
                _ => (67, "1.20240101.01.00".to_string()),
            };
            let mut handle = self.sabr_engine.create_stream(SabrStreamOptions {
                video_id: desc.video_id.clone(),
                server_abr_streaming_url: abr_url,
                video_playback_ustreamer_config: desc
                    .video_playback_ustreamer_config
                    .clone()
                    .unwrap_or_default(),
                formats: desc.formats.clone(),
                po_token: desc.po_token.clone(),
                client_name,
                client_version,
            });
            match handle.stream.next().await {
                Some(Ok(first_chunk)) => {
                    let chained = futures::stream::once(async move { Ok(first_chunk) })
                        .chain(handle.stream);
                    return Response::builder()
                        .status(StatusCode::OK)
                        .header(header::CONTENT_TYPE, handle.mime_type)
                        .header(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*")
                        .header(
                            header::ACCESS_CONTROL_EXPOSE_HEADERS,
                            "Content-Range, Content-Length, Accept-Ranges",
                        )
                        .header("access-control-allow-private-network", "true")
                        .body(Body::from_stream(chained))
                        .unwrap_or_else(|_| {
                            text_response(StatusCode::INTERNAL_SERVER_ERROR, "SABR response error")
                        });
                }
                Some(Err(err)) => {
                    return text_response(
                        StatusCode::BAD_GATEWAY,
                        &format!("SABR stream error: {err}"),
                    );
                }
                None => {
                    return text_response(
                        StatusCode::BAD_GATEWAY,
                        "SABR stream ended without media segments",
                    );
                }
            }
        }

        // Bind resolved URL, UA, and media_fast pool inside MediaHandle (no HEAD).
        let ua = desc
            .user_agent
            .as_deref()
            .unwrap_or_else(|| yt_identity::ua_for_client(&desc.client));
        let tc = desc
            .media_transport
            .as_deref()
            .cloned()
            .unwrap_or_else(|| (*self.resolver.media_transport()).clone());
        let mut media = match yt_transport::MediaHandle::from_resolved(
            desc.target_url.clone(),
            ua.to_string(),
            tc,
            desc.content_length,
            desc.initial_chunk.clone(),
        ) {
            Ok(m) => m,
            Err(msg) => {
                let status = if msg.contains("Forbidden") {
                    StatusCode::FORBIDDEN
                } else {
                    StatusCode::BAD_REQUEST
                };
                return text_response(status, &msg);
            }
        };

        let mut total_length = media.content_length().unwrap_or(0);
        if total_length == 0 {
            total_length = media.ensure_content_length().await.unwrap_or(0);
        }

        // Common response headers.
        let mut builder = Response::builder()
            .header(header::ACCEPT_RANGES, "bytes")
            .header(header::CONTENT_TYPE, desc.mime_type.clone())
            .header(header::ACCESS_CONTROL_ALLOW_ORIGIN, "*")
            .header(
                header::ACCESS_CONTROL_EXPOSE_HEADERS,
                "Content-Range, Content-Length, Accept-Ranges",
            );

        // HEAD request: ZERO upstream work, instant reply.
        if req.method == "HEAD" {
            if total_length > 0 {
                builder = builder.header(header::CONTENT_LENGTH, total_length.to_string());
            }
            return builder
                .status(StatusCode::OK)
                .body(Body::empty())
                .expect("static response");
        }

        let range_header = req.range_header.clone();
        let parsed_range = if total_length > 0 {
            match parse_range(range_header.as_deref(), total_length) {
                RangeParseResult::None => None,
                RangeParseResult::Unsatisfiable => {
                    let mut resp = text_response(
                        StatusCode::RANGE_NOT_SATISFIABLE,
                        "Range Not Satisfiable",
                    );
                    resp.headers_mut().insert(
                        header::CONTENT_RANGE,
                        HeaderValue::from_str(&format!("bytes */{}", total_length))
                            .expect("ascii"),
                    );
                    return resp;
                }
                RangeParseResult::Satisfiable(r) => Some(r),
            }
        } else {
            None
        };

        let start = parsed_range.as_ref().map(|r| r.start).unwrap_or(0);
        let actual_end: Option<u64> = if let Some(r) = &parsed_range {
            Some(r.end)
        } else if total_length > 0 {
            Some(total_length - 1)
        } else {
            None
        };
        let actual_length: Option<u64> = actual_end.map(|end| end - start + 1);

        // Response status and headers.
        if let Some(len) = actual_length {
            builder = builder.header(header::CONTENT_LENGTH, len.to_string());
        }
        let is_partial = total_length > 0 && (parsed_range.is_some() || actual_end.is_some());
        let status = if is_partial {
            builder = builder.header(
                header::CONTENT_RANGE,
                format!(
                    "bytes {}-{}/{}",
                    start,
                    actual_end.map(|e| e.to_string()).unwrap_or_default(),
                    total_length
                ),
            );
            StatusCode::PARTIAL_CONTENT
        } else {
            StatusCode::OK
        };
        builder = builder.status(status);

        let client_signal = CancelToken::new();
        let is_probe_or_small = actual_length.map(|l| l <= 256 * 1024).unwrap_or(false);
        let bitrate = desc.bitrate_bps.unwrap_or(160_000);

        // =========================================================================
        // L1: CACHE HIT? (comm12.md) — zero admission permits, zero upstream.
        // =========================================================================
        let is_cache_hit = self
            .cache
            .has_range(&desc.video_id, desc.itag, start, actual_end);

        if is_cache_hit {
            if let Some(len) = actual_length {
                if len <= 256 * 1024 {
                    let buf = self.cache.read_direct(&desc, start, len).await;
                    if buf.len() as u64 != len {
                        eprintln!(
                            "[gateway] Truncated cache hit: video={} range={}-{:?} expected={} actual={}",
                            desc.video_id,
                            start,
                            actual_end,
                            len,
                            buf.len()
                        );
                        return text_response(
                            StatusCode::BAD_GATEWAY,
                            "Cached range truncated",
                        );
                    }
                    return builder
                        .body(Body::from(Bytes::from(buf)))
                        .expect("static response");
                }
            }
            let raw_stream = self
                .cache
                .create_range_stream(&desc, start, actual_end, client_signal.clone());
            let mut gov = if !is_probe_or_small {
                Some(self.pacer.governor(bitrate, client_signal.clone()))
            } else {
                None
            };
            let promised = actual_length;
            let vid = desc.video_id.clone();
            let governed = async_stream::stream! {
                use futures::StreamExt;
                let mut inner = Box::pin(raw_stream);
                let mut emitted: u64 = 0;
                while let Some(item) = inner.next().await {
                    match item {
                        Ok(chunk) => {
                            if let Some(ref mut g) = gov {
                                if !g.permit(chunk.len()).await {
                                    return;
                                }
                            }
                            emitted += chunk.len() as u64;
                            yield Ok(chunk);
                        }
                        Err(e) => {
                            yield Err(e);
                            return;
                        }
                    }
                }
                if let Some(exp) = promised {
                    if emitted != exp {
                        eprintln!(
                            "[gateway] Truncated cached 206 aborted: video={} expected={} actual={}",
                            vid, exp, emitted
                        );
                        yield Err(std::io::Error::new(
                            std::io::ErrorKind::UnexpectedEof,
                            format!("Truncated cached stream: expected {exp}, got {emitted}"),
                        ));
                    }
                }
            };
            let stream = self.watch_stream(governed, &desc, &client_signal);
            return builder
                .body(Body::from_stream(stream))
                .expect("static response");
        }

        // =========================================================================
        // SINGLE CUSTODIAN (Reassembly) + ONE UPSTREAM STREAM (SharedUpstreamStream)
        // =========================================================================
        if let Some(end) = actual_end {
            let track_entry = self.cache.get_entry(&desc);
            let mut reassembly = Reassembly::new(start, end);

            // Seed any contiguous/present blocks already on disk into Reassembly.
            let start_block = start / BLOCK_SIZE;
            let end_block = end / BLOCK_SIZE;
            for b in start_block..=end_block {
                if track_entry.block_state_at(b) == BLOCK_PRESENT {
                    let b_start = (b * BLOCK_SIZE).max(start);
                    let b_end = (((b + 1) * BLOCK_SIZE) - 1).min(end);
                    let len = (b_end - b_start + 1) as usize;
                    if let Ok(buf) = track_entry.read_at(b_start, len).await {
                        if !buf.is_empty() {
                            reassembly.ingest(yt_transport::Segment {
                                offset: b_start,
                                bytes: Bytes::from(buf),
                            });
                        }
                    }
                }
            }

            let upstream = if !matches!(reassembly.state(), ReadState::Complete) {
                let media = media.with_opened_stream(
                    desc.opened_stream.as_ref().and_then(|s| s.take()),
                );
                let fetch_from = if start < BLOCK_SIZE { 0 } else { start };
                Some(track_entry.get_or_start_upstream(fetch_from, media))
            } else {
                None
            };

            let mut first_chunk: Option<Bytes> = None;
            let (reader_id, mut watch_rx) = match upstream.as_ref() {
                Some(u) => {
                    let (id, rx) = u.attach_reader();
                    (Some(id), Some(rx))
                }
                None => (None, None),
            };

            // Wait for the first contiguous chunk (or terminal failure) BEFORE
            // sending HTTP 206 headers, so an upstream 403/error returns 502.
            loop {
                if let Some(ref mut rx) = watch_rx {
                    let _ = *rx.borrow_and_update();
                }
                if let (Some(u), Some(id)) = (upstream.as_ref(), reader_id) {
                    u.drain_into(id, &mut reassembly);
                } else {
                    reassembly.seal();
                }
                if let Some(chunk) = reassembly.next_contiguous() {
                    first_chunk = Some(chunk);
                    break;
                }
                match reassembly.state() {
                    ReadState::Complete => break,
                    ReadState::Truncated { expected, actual } => {
                        return text_response(
                            StatusCode::BAD_GATEWAY,
                            &format!("Upstream truncated: expected {expected}, got {actual}"),
                        );
                    }
                    ReadState::Failed(msg) => {
                        return text_response(
                            StatusCode::BAD_GATEWAY,
                            &format!("Upstream streaming error: {msg}"),
                        );
                    }
                    ReadState::NeedMore => {
                        let Some(ref mut rx) = watch_rx else {
                            return text_response(
                                StatusCode::BAD_GATEWAY,
                                "Upstream stream unavailable",
                            );
                        };
                        tokio::select! {
                            changed = tokio::time::timeout(
                                Duration::from_secs(10), rx.changed()
                            ) => {
                                match changed {
                                    Ok(Ok(())) => {}
                                    Ok(Err(_)) => return text_response(
                                        StatusCode::BAD_GATEWAY,
                                        "Upstream notification channel closed",
                                    ),
                                    Err(_) => return text_response(
                                        StatusCode::GATEWAY_TIMEOUT,
                                        "Timed out waiting for upstream media",
                                    ),
                                }
                            }
                            _ = client_signal.cancelled() => {
                                return text_response(StatusCode::OK, "");
                            }
                        }
                    }
                }
            }

            let mut gov = if !is_probe_or_small {
                Some(self.pacer.governor(bitrate, client_signal.clone()))
            } else {
                None
            };
            let vid = desc.video_id.clone();
            let cancel_stream = client_signal.clone();
            let body_stream = async_stream::stream! {
                if let Some(first) = first_chunk {
                    if let Some(ref mut g) = gov {
                        if !g.permit(first.len()).await {
                            return;
                        }
                    }
                    yield Ok(first);
                }
                loop {
                    if let Some(ref mut rx) = watch_rx {
                        let _ = *rx.borrow_and_update();
                    }
                    if let (Some(u), Some(id)) = (upstream.as_ref(), reader_id) {
                        u.drain_into(id, &mut reassembly);
                    }
                    while let Some(chunk) = reassembly.next_contiguous() {
                        if let Some(ref mut g) = gov {
                            if !g.permit(chunk.len()).await {
                                return;
                            }
                        }
                        yield Ok(chunk);
                    }
                    match reassembly.state() {
                        ReadState::Complete => {
                            let emitted = reassembly.emitted();
                            let expected = reassembly.expected();
                            if emitted != expected {
                                eprintln!(
                                    "[gateway] Contract violation: video={} range={}-{} expected={} actual={}",
                                    vid, start, end, expected, emitted
                                );
                                yield Err(std::io::Error::new(
                                    std::io::ErrorKind::UnexpectedEof,
                                    format!("Contract violation: expected {expected}, got {emitted}"),
                                ));
                            }
                            break;
                        }
                        ReadState::Truncated { expected, actual } => {
                            eprintln!(
                                "[gateway] Truncated 206 aborted: video={} range={}-{} expected={} actual={}",
                                vid, start, end, expected, actual
                            );
                            yield Err(std::io::Error::new(
                                std::io::ErrorKind::UnexpectedEof,
                                format!("Truncated stream: expected {expected}, got {actual}"),
                            ));
                            break;
                        }
                        ReadState::Failed(msg) => {
                            yield Err(std::io::Error::new(std::io::ErrorKind::Other, msg));
                            break;
                        }
                        ReadState::NeedMore => {
                            let Some(ref mut rx) = watch_rx else {
                                break;
                            };
                            tokio::select! {
                                res = rx.changed() => {
                                    if res.is_err() {
                                        // A closed channel can never produce new bytes;
                                        // terminating avoids a 100% CPU spin here.
                                        reassembly.fail(
                                            "upstream notification channel closed".into()
                                        );
                                    }
                                }
                                _ = cancel_stream.cancelled() => break,
                            }
                        }
                    }
                }
            };
            let watched = self.watch_stream(body_stream, &desc, &client_signal);
            return builder
                .body(Body::from_stream(watched))
                .expect("static response");
        }

        // Fallback when total_length is unknown (`actual_end == None`).
        let start_block = start / BLOCK_SIZE;
        let intent = self.classify_intent(
            &req,
            parsed_range.as_ref().map(|r| r.start),
            &format!("/api/stream/{}", video_id),
        );

        let (entry, _follower_guard) = self.coalescer.join(
            &desc,
            start_block,
            intent,
            &client_ip,
            client_signal.clone(),
        );
        if let Err(err) = entry.ready().await {
            use crate::stream::coalescer::CoalescerError as Ce;
            match err {
                Ce::Saturated => {
                    let mut resp = text_response(
                        StatusCode::SERVICE_UNAVAILABLE,
                        "Upstream admission queue saturated",
                    );
                    resp.headers_mut().insert(
                        header::RETRY_AFTER,
                        HeaderValue::from_str(&self.admission.retry_after().to_string())
                            .expect("ascii"),
                    );
                    return resp;
                }
                Ce::Timeout => {
                    return text_response(
                        StatusCode::GATEWAY_TIMEOUT,
                        "Gateway timeout waiting for upstream admission",
                    )
                }
                Ce::Abort => return text_response(StatusCode::OK, ""),
                Ce::Upstream(msg) => {
                    return text_response(
                        StatusCode::BAD_GATEWAY,
                        &format!("Upstream streaming error: {}", msg),
                    )
                }
            }
        }

        let raw_stream = self
            .cache
            .create_range_stream(&desc, start, actual_end, client_signal.clone());
        let raw_stream = self.watch_stream(raw_stream, &desc, &client_signal);
        if is_probe_or_small {
            return builder
                .body(Body::from_stream(raw_stream))
                .expect("static response");
        }
        let paced = self.pacer.pace(raw_stream, bitrate, client_signal.clone());
        builder
            .body(Body::from_stream(paced))
            .expect("static response")
    }

    /// Wrap a byte stream with watchdog byte accounting.
    fn watch_stream<S>(
        &self,
        stream: S,
        desc: &Descriptor,
        signal: &CancelToken,
    ) -> impl futures::Stream<Item = std::io::Result<bytes::Bytes>> + Send + 'static
    where
        S: futures::Stream<Item = std::io::Result<bytes::Bytes>> + Send + 'static,
    {
        let watchdog = self.watchdog.clone();
        let stream_id = format!(
            "{}_{}_{}",
            desc.video_id,
            crate::stream::cache_entry::now_millis(),
            rand_suffix()
        );
        let client_name = desc.client.clone();
        let video_id = desc.video_id.clone();
        watchdog.watch(&stream_id, &client_name, &video_id);

        let signal2 = signal.clone();
        let wrapped = async_stream::stream! {
            // Unwatch when the stream drops or the client disconnects.
            let _unwatch = UnwatchGuard {
                watchdog: watchdog.clone(),
                stream_id: stream_id.clone(),
            };
            let _signal_guard = SignalGuard { signal: signal2 };
            let mut inner = Box::pin(stream);
            use futures::StreamExt;
            while let Some(item) = inner.next().await {
                if let Ok(ref chunk) = item {
                    watchdog.record_bytes(&stream_id, chunk.len() as u64);
                }
                yield item;
            }
        };
        wrapped
    }

    /// DASH MPD manifest handler (`/api/stream/:videoId/manifest.mpd`).
    pub async fn handle_manifest(&self, video_id: &str, base_url: &str) -> Response<Body> {
        let desc = match self.resolver.resolve(video_id).await {
            Ok(d) => d,
            Err(err) => {
                let body = serde_json::json!({ "error": format!("Resolve error: {}", err) });
                return Response::builder()
                    .status(StatusCode::BAD_GATEWAY)
                    .header(header::CONTENT_TYPE, "application/json")
                    .body(Body::from(body.to_string()))
                    .expect("static response");
            }
        };

        let formats = if desc.formats.is_empty() {
            vec![crate::stream::resolver::FormatInfo {
                itag: if desc.itag > 0 { desc.itag as u64 } else { 251 },
                mime_type: desc.mime_type.clone(),
                bitrate: desc.bitrate_bps.unwrap_or(160_000),
                audio_sample_rate: None,
                last_modified: None,
            }]
        } else {
            desc.formats.clone()
        };

        let duration_sec = desc.duration_ms.unwrap_or(180_000) as f64 / 1000.0;
        let manifest = self
            .sabr_engine
            .generate_dash_mpd(video_id, duration_sec, &formats, base_url);

        Response::builder()
            .status(StatusCode::OK)
            .header(header::CONTENT_TYPE, "application/dash+xml")
            .body(Body::from(manifest))
            .expect("static response")
    }
}

struct UnwatchGuard {
    watchdog: Arc<StreamWatchdog>,
    stream_id: String,
}

impl Drop for UnwatchGuard {
    fn drop(&mut self) {
        self.watchdog.unwatch(&self.stream_id);
    }
}

struct SignalGuard {
    signal: CancelToken,
}

impl Drop for SignalGuard {
    fn drop(&mut self) {
        // Mirror Node: on client disconnect the paced/raw streams are
        // destroyed; the range reader observes cancellation next read.
        self.signal.cancel();
    }
}

fn rand_suffix() -> String {
    use rand::Rng;
    let mut rng = rand::thread_rng();
    let n: u64 = rng.gen();
    format!("{:x}", n)
}

/// Extract `GatewayRequest` from an axum request (query params + headers).
pub fn gateway_request_from_parts(
    req: &Request<Body>,
    video_id: Option<String>,
    client_ip: String,
    trust_proxy: bool,
) -> GatewayRequest {
    let query = parse_query(req.uri().query());
    GatewayRequest {
        video_id: video_id.or_else(|| {
            query
                .get("id")
                .cloned()
                .or_else(|| query.get("videoId").cloned())
        }),
        method: req.method().to_string(),
        range_header: req
            .headers()
            .get(header::RANGE)
            .and_then(|v| v.to_str().ok())
            .map(String::from),
        query_prefetch: query.get("prefetch").cloned(),
        x_purpose: req
            .headers()
            .get("x-purpose")
            .and_then(|v| v.to_str().ok())
            .map(String::from),
        // A client can forge this header. Only a trusted proxy may supply it.
        x_forwarded_for: if trust_proxy {
            req.headers()
                .get("x-forwarded-for")
                .and_then(|v| v.to_str().ok())
                .and_then(|v| v.split(',').next())
                .map(|v| v.trim().to_string())
                .filter(|v| !v.is_empty())
        } else {
            None
        },
        client_ip,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[tokio::test]
    async fn classify_intent() {
        let store = crate::stream::store::StreamStore::open(None, true).unwrap();
        let attest = crate::stream::attest::AttestClient::new(std::path::Path::new("/tmp"));
        let health = crate::stream::health_mgr::ClientHealthManager::new();
        let resolver = StreamResolver::new(Arc::new(store), attest, health, None);
        let cache = SparseBlockCache::new(tempfile::tempdir().unwrap(), 512);
        let admission = crate::stream::admission::AsyncAdmission::new(6, 4, 64, Duration::from_secs(8), 2);
        let coalescer = StreamCoalescer::new(cache.clone(), admission.clone());
        let pacer = Arc::new(StreamPacer::new());
        let watchdog = StreamWatchdog::new();
        let sabr = SabrEngine::new();
        let gateway = StreamGateway::new(
            resolver,
            cache,
            admission,
            coalescer,
            pacer,
            watchdog,
            sabr,
        );

        let base = GatewayRequest {
            video_id: Some("v".into()),
            method: "GET".into(),
            range_header: None,
            query_prefetch: None,
            x_purpose: None,
            x_forwarded_for: None,
            client_ip: "127.0.0.1".into(),
        };

        assert_eq!(gateway.classify_intent(&base, None, "/api/stream/v"), Priority::Playback);
        assert_eq!(
            gateway.classify_intent(&base, Some(1000), "/api/stream/v"),
            Priority::Seek
        );
        assert_eq!(
            gateway.classify_intent(&base, None, "/api/stream/v/segment/1.m4s"),
            Priority::Segment
        );
        let mut prefetch_req = base.clone();
        prefetch_req.x_purpose = Some("prefetch".into());
        assert_eq!(
            gateway.classify_intent(&prefetch_req, None, "/api/stream/v"),
            Priority::Prefetch
        );
    }
}
