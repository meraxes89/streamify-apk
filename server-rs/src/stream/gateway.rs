//! Port of `server/src/slices/stream/gateway.js` — the L1-L4 stream
//! request pipeline.

use std::io;
use std::pin::Pin;
use std::sync::Arc;
use std::task::{Context, Poll};

use axum::body::Body;
use axum::http::{header, HeaderValue, StatusCode};
use axum::response::{IntoResponse, Response};
use bytes::Bytes;
use futures::{Stream, StreamExt};
use tokio_util::sync::CancellationToken;

use super::admission::Priority;
use super::coalescer::CoalesceError;
use super::stream_watch::StreamWatch;
use crate::range::SatisfiableRange;
use crate::range::{parse_range, ParsedRange};
use crate::state::AppState;
use crate::stream::{StreamDescriptor, BLOCK_SIZE};

/// Port of `StreamGateway.handleRequest`.
///
/// Layers:
/// 1. Resolve descriptor (coalesced inside the resolver).
/// 2. Enforce the `.googlevideo.com` upstream host.
/// 3. HEAD handling (zero upstream range work).
/// 4. L1 cache-hit path (zero admission permits).
/// 5. L2 coalescer + L3 admission for cold misses (503 + Retry-After on
///    saturation, 504 on timeout).
/// 6. L4 per-client streaming (watchdog + pacer for ranges > 256 KiB).
pub async fn handle_request(
    state: &AppState,
    method: &axum::http::Method,
    uri: &axum::http::Uri,
    headers: &axum::http::HeaderMap,
    path_video_id: Option<&str>,
    query: &std::collections::HashMap<String, String>,
    remote: Option<std::net::SocketAddr>,
) -> Response {
    let video_id = path_video_id
        .map(str::to_string)
        .or_else(|| query.get("id").cloned())
        .or_else(|| query.get("videoId").cloned());
    let Some(video_id) = video_id else {
        return text_response(StatusCode::BAD_REQUEST, "videoId required");
    };

    let client_ip = state.forwarded_ip(headers, remote);

    // 1. Resolve descriptor (coalesced via single-flight inside resolver).
    let desc = match state.resolver.resolve(&video_id).await {
        Ok(desc) => desc,
        Err(err) => {
            return text_response(StatusCode::BAD_GATEWAY, &format!("Resolve error: {err}"));
        }
    };

    // (The Node server branches to the SABR engine here when
    // `desc.isSabr`. The innertube-rs resolver always produces
    // progressive itag-251/140 URLs, so descriptors are never SABR —
    // see ADR-016.)

    // 2. Enforce the upstream host.
    let target_url = desc.target_url.clone();
    let parsed_url = match url::Url::parse(&target_url) {
        Ok(u) => u,
        Err(_) => return text_response(StatusCode::BAD_REQUEST, "Invalid stream target"),
    };
    let upstream_host = parsed_url.host_str().unwrap_or("");
    if !upstream_host.ends_with(".googlevideo.com") {
        return text_response(StatusCode::FORBIDDEN, "Forbidden upstream domain");
    }

    let mut total_length = desc.content_length.unwrap_or(0);
    if total_length == 0 {
        // HEAD-probe the upstream for the length (3 s timeout).
        if let Ok(head) = state
            .http
            .head(&target_url)
            .timeout(std::time::Duration::from_millis(3000))
            .send()
            .await
        {
            if let Some(cl) = head
                .headers()
                .get(header::CONTENT_LENGTH)
                .and_then(|v| v.to_str().ok())
            {
                if let Ok(cl) = cl.parse::<u64>() {
                    total_length = cl;
                }
            }
        }
    }

    // (TCP_NODELAY is set on every accepted socket in the accept loop and
    // on the shared upstream client — the Rust equivalent of Node's
    // `req.raw.socket.setNoDelay(true)` + undici nodelay.)

    // Common response headers.
    let mut base_headers = axum::http::HeaderMap::new();
    let _ = base_headers.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    if let Ok(v) = HeaderValue::from_str(&desc.mime_type) {
        let _ = base_headers.insert(header::CONTENT_TYPE, v);
    }
    let _ = base_headers.insert(
        header::ACCESS_CONTROL_ALLOW_ORIGIN,
        HeaderValue::from_static("*"),
    );
    let _ = base_headers.insert(
        header::ACCESS_CONTROL_EXPOSE_HEADERS,
        HeaderValue::from_static("Content-Range, Content-Length, Accept-Ranges"),
    );

    // 3. HEAD request: zero range work, instant reply.
    if method == axum::http::Method::HEAD {
        if total_length > 0 {
            let _ = base_headers.insert(
                header::CONTENT_LENGTH,
                HeaderValue::from_str(&total_length.to_string()).unwrap(),
            );
        }
        return with_headers(
            Response::builder()
                .status(StatusCode::OK)
                .body(Body::empty())
                .unwrap(),
            &base_headers,
        );
    }

    // 4. Range parsing.
    let range_header = headers
        .get(header::RANGE)
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);

    let mut range: Option<SatisfiableRange> = None;
    if total_length > 0 && range_header.is_some() {
        match parse_range(range_header.as_deref(), total_length) {
            ParsedRange::Unsatisfiable => {
                let mut response = text_response(StatusCode::RANGE_NOT_SATISFIABLE, "Range Not Satisfiable");
                response.headers_mut().insert(
                    header::CONTENT_RANGE,
                    HeaderValue::from_str(&format!("bytes */{total_length}")).unwrap(),
                );
                return response;
            }
            ParsedRange::Range(r) => range = Some(r),
            ParsedRange::None => {}
        }
    }

    let start = range.as_ref().map(|r| r.start).unwrap_or(0);
    let actual_end: Option<u64> = range
        .as_ref()
        .map(|r| Some(r.end))
        .unwrap_or_else(|| (total_length > 0).then_some(total_length - 1));
    let actual_length: Option<u64> = actual_end.map(|end| end - start + 1);

    if let Some(len) = actual_length {
        let _ = base_headers.insert(
            header::CONTENT_LENGTH,
            HeaderValue::from_str(&len.to_string()).unwrap(),
        );
    }
    let status = if total_length > 0 && (range.is_some() || actual_end.is_some()) {
        let end = actual_end.unwrap_or(total_length - 1);
        let _ = base_headers.insert(
            header::CONTENT_RANGE,
            HeaderValue::from_str(&format!("bytes {start}-{end}/{total_length}")).unwrap(),
        );
        StatusCode::PARTIAL_CONTENT
    } else {
        StatusCode::OK
    };

    // 5. L1 cache hit? Zero admission permits, zero upstream fetches.
    let is_cache_hit = state
        .cache
        .has_range(&desc.video_id, desc.itag, start, actual_end);

    if is_cache_hit {
        // Slab optimization: direct synchronous read for <= 256 KiB.
        if let Some(len) = actual_length {
            if len <= BLOCK_SIZE {
                match state.cache.read_direct(&desc, start, len).await {
                    Ok(buf) => {
                        let mut response = with_headers(
                            Response::builder()
                                .status(status)
                                .body(Body::from(buf))
                                .unwrap(),
                            &base_headers,
                        );
                        let _ = &mut response;
                        return response;
                    }
                    Err(err) => {
                        return text_response(
                            StatusCode::INTERNAL_SERVER_ERROR,
                            &format!("Cache read error: {err}"),
                        );
                    }
                }
            }
        }
        // Independent cache read stream (own backpressure).
        let raw = state.cache.create_range_stream(
            &desc,
            start,
            actual_end,
            CancellationToken::new(),
        );
        return stream_response(state, &desc, raw, status, &base_headers, actual_length);
    }

    // 6. L2 coalescer + L3 admission for cold misses. Followers attach to
    //    the leader's block readiness and consume no admission permit.
    let start_block = start / BLOCK_SIZE;
    let intent = classify_intent(headers, uri, range.as_ref());
    let entry = state
        .coalescer
        .join(&desc, start_block, intent, &client_ip, &CancellationToken::new());

    if let Err(err) = entry.ready().await {
        return match err {
            CoalesceError::Saturated => {
                let mut response = text_response(
                    StatusCode::SERVICE_UNAVAILABLE,
                    "Upstream admission queue saturated",
                );
                let retry_after = state.admission.retry_after();
                let _ = response.headers_mut().insert(
                    header::RETRY_AFTER,
                    HeaderValue::from_str(&retry_after.to_string()).unwrap(),
                );
                response
            }
            CoalesceError::Timeout => text_response(
                StatusCode::GATEWAY_TIMEOUT,
                "Gateway timeout waiting for upstream admission",
            ),
            CoalesceError::Aborted => {
                // Client disconnected — 499 (Node returns nothing).
                Response::builder()
                    .status(StatusCode::from_u16(499).unwrap_or(StatusCode::BAD_GATEWAY))
                    .body(Body::empty())
                    .unwrap()
            }
            CoalesceError::Upstream(err) => text_response(
                StatusCode::BAD_GATEWAY,
                &format!("Upstream streaming error: {err}"),
            ),
        };
    }

    // 7. L4: every client (leader or follower) reads independently from
    //    the block cache with its own backpressure.
    let raw =
        state
            .cache
            .create_range_stream(&desc, start, actual_end, CancellationToken::new());
    stream_response(state, &desc, raw, status, &base_headers, actual_length)
}

fn stream_response<S>(
    state: &AppState,
    desc: &StreamDescriptor,
    raw: S,
    status: StatusCode,
    base_headers: &axum::http::HeaderMap,
    actual_length: Option<u64>,
) -> Response
where
    S: Stream<Item = io::Result<Bytes>> + Unpin + Send + 'static,
{
    // P1 attestation watchdog: monitor real-time streaming bytes.
    let stream_id = format!(
        "{}_{}_{}",
        desc.video_id,
        crate::util::epoch_ms(),
        random_suffix()
    );
    state.watchdog.watch(&stream_id, &desc.client, &desc.video_id);
    let watched = StreamWatch::new(raw, state.watchdog.clone(), stream_id);

    // P1 Wi-Fi bufferbloat pacing: bypass probes <= 256 KiB; pace large
    // streams with the 2-phase token bucket.
    let is_probe_or_small_range = actual_length.is_some_and(|len| len <= BLOCK_SIZE);
    let body = if is_probe_or_small_range {
        Body::from_stream(watched)
    } else {
        let bitrate = desc.bitrate_bps.unwrap_or(160_000);
        let paced = state.pacer.pace(watched, bitrate);
        Body::from_stream(paced)
    };

    with_headers(
        Response::builder().status(status).body(body).unwrap(),
        base_headers,
    )
}

/// Classifies request intent for priority admission.
/// 0: playback, 1: seek, 2: segment, 3: prefetch.
fn classify_intent(
    headers: &axum::http::HeaderMap,
    uri: &axum::http::Uri,
    range: Option<&SatisfiableRange>,
) -> Priority {
    if headers
        .get("x-purpose")
        .and_then(|v| v.to_str().ok())
        == Some("prefetch")
    {
        return Priority::Prefetch;
    }
    let url = uri
        .path_and_query()
        .map(|pq| pq.as_str().to_string())
        .unwrap_or_default();
    if url.ends_with(".m4s") || url.contains("/segment/") {
        return Priority::Segment;
    }
    if range.is_some_and(|r| r.start > 0) {
        return Priority::Seek;
    }
    Priority::Playback
}

fn with_headers(mut response: Response, headers: &axum::http::HeaderMap) -> Response {
    for (k, v) in headers.iter() {
        response.headers_mut().insert(k.clone(), v.clone());
    }
    response
}

fn text_response(status: StatusCode, body: &str) -> Response {
    (
        status,
        [
            (header::CONTENT_TYPE, HeaderValue::from_static("text/plain")),
        ],
        body.to_string(),
    )
        .into_response()
}

fn random_suffix() -> String {
    // Node: Math.random().toString(36).slice(2)
    use std::time::{SystemTime, UNIX_EPOCH};
    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.subsec_nanos() as u64 ^ d.as_secs())
        .unwrap_or(0);
    let mut x = nanos.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
    let mut out = String::new();
    for _ in 0..8 {
        x = x.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
        out.push(std::char::from_digit((x >> 33) as u32 % 36, 36).unwrap_or('0'));
    }
    out
}
