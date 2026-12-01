//! Port of the `@fastify/static` + SPA-fallback delivery half of
//! `server/src/app.js`.
//!
//! * Serves `public/` (atomic symlink → `bundles/<sha256>/`).
//! * Precompressed `.br` / `.gz` variants with `Content-Encoding`.
//! * `no-store` on `index.html`, `public, max-age=31536000, immutable`
//!   on `.wasm` / `.js`.
//! * SPA fallback to `index.html`; `/api/*` 404s with the Node body.

pub mod bundle_gate;
pub mod updater;
pub mod zip;

use std::path::{Component, Path, PathBuf};

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, HeaderValue, Method, StatusCode};
use axum::response::{IntoResponse, Response};
use bytes::Bytes;
use futures::StreamExt;

use crate::state::AppState;

const READ_CHUNK: usize = 1024 * 1024; // 1 MiB

/// `GET/POST/… /<anything-not-api>` — static delivery + SPA fallback.
pub async fn static_fallback(
    State(state): State<AppState>,
    request: axum::http::Request<axum::body::Body>,
) -> Response {
    let method = request.method().clone();
    let raw_path = request.uri().path().to_string();
    let accept_encoding = request
        .headers()
        .get(header::ACCEPT_ENCODING)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_lowercase();
    let range_header = request
        .headers()
        .get(header::RANGE)
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);
    let if_none_match = request
        .headers()
        .get(header::IF_NONE_MATCH)
        .and_then(|v| v.to_str().ok())
        .map(str::to_string);

    if raw_path.starts_with("/api/") {
        return (
            StatusCode::NOT_FOUND,
            axum::Json(serde_json::json!({ "error": "Not Found" })),
        )
            .into_response();
    }

    let decoded = percent_decode_path(&raw_path);
    let root = state.public_dir.clone();

    let (serve_path, is_index) = resolve_static_path(&root, &decoded);
    let Some(serve_path) = serve_path else {
        return (StatusCode::NOT_FOUND, "Not Found").into_response();
    };

    serve_file(
        &serve_path,
        is_index,
        &method,
        &accept_encoding,
        range_header.as_deref(),
        if_none_match.as_deref(),
    )
    .await
}

/// Map a request path onto the public root, with directory → index.html
/// resolution. Returns `(path, is_index)`.
fn resolve_static_path(root: &Path, decoded: &str) -> (Option<PathBuf>, bool) {
    let cleaned = sanitize_path(decoded);
    let Some(cleaned) = cleaned else {
        return (Some(root.join("index.html")), true);
    };
    let mut full = root.to_path_buf();
    if cleaned.is_empty() {
        return (Some(root.join("index.html")), true);
    }
    for seg in cleaned.split('/') {
        full.push(seg);
    }
    if full.is_dir() {
        return (Some(full.join("index.html")), true);
    }
    if full.is_file() {
        return (Some(full), false);
    }
    // SPA fallback.
    (Some(root.join("index.html")), true)
}

/// Lexically strip dot-segments; reject null bytes. Returns None when the
/// path must be rejected outright.
fn sanitize_path(decoded: &str) -> Option<String> {
    if decoded.contains('\0') {
        return None;
    }
    let mut parts: Vec<&str> = Vec::new();
    for seg in decoded.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                // Traversal is clamped to root (send-like behavior).
                parts.pop();
            }
            s => parts.push(s),
        }
    }
    Some(parts.join("/"))
}

fn percent_decode_path(raw: &str) -> String {
    percent_encoding::percent_decode_str(raw)
        .decode_utf8_lossy()
        .to_string()
}

async fn serve_file(
    path: &Path,
    is_index: bool,
    method: &Method,
    accept_encoding: &str,
    range_header: Option<&str>,
    if_none_match: Option<&str>,
) -> Response {
    // Precompressed variant negotiation (br first, then gzip): the
    // variants are siblings named `<file>.br` / `<file>.gz`.
    let br_variant = append_extension(path, "br");
    let gz_variant = append_extension(path, "gz");
    let mut encoding: Option<&'static str> = None;
    let mut serving_path = path.to_path_buf();
    if accept_encoding.contains("br") && br_variant.is_file() {
        serving_path = br_variant;
        encoding = Some("br");
    } else if accept_encoding.contains("gzip") && gz_variant.is_file() {
        serving_path = gz_variant;
        encoding = Some("gzip");
    }

    let Ok(meta) = tokio::fs::metadata(&serving_path).await else {
        return (StatusCode::NOT_FOUND, "Not Found").into_response();
    };
    let size = meta.len();
    let mtime_ms = meta
        .modified()
        .ok()
        .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
        .map(|d| d.as_millis())
        .unwrap_or(0);
    let etag = format!("\"{size:x}-{mtime_ms:x}\"");

    // Conditional GET.
    if let Some(inm) = if_none_match {
        if inm.contains(&etag) || inm == "*" {
            let mut response = Response::builder().status(StatusCode::NOT_MODIFIED).body(Body::empty()).unwrap();
            response
                .headers_mut()
                .insert(header::ETAG, HeaderValue::from_str(&etag).unwrap());
            return response;
        }
    }

    let content_type = content_type_for(path);
    let mut headers = axum::http::HeaderMap::new();
    let _ = headers.insert(header::CONTENT_TYPE, HeaderValue::from_str(&content_type).unwrap());
    let _ = headers.insert(header::ACCEPT_RANGES, HeaderValue::from_static("bytes"));
    let _ = headers.insert(header::ETAG, HeaderValue::from_str(&etag).unwrap());
    let _ = headers.insert(header::VARY, HeaderValue::from_static("Accept-Encoding"));
    if let Some(enc) = encoding {
        let _ = headers.insert(
            header::CONTENT_ENCODING,
            HeaderValue::from_str(enc).unwrap(),
        );
    }

    // Cache-Control per the Node setHeaders callback.
    let name = path.file_name().and_then(|n| n.to_str()).unwrap_or("");
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_lowercase();
    if name == "index.html" || is_index {
        let _ = headers.insert(
            header::CACHE_CONTROL,
            HeaderValue::from_static("no-store, no-cache, must-revalidate, proxy-revalidate"),
        );
        let _ = headers.insert(header::PRAGMA, HeaderValue::from_static("no-cache"));
        let _ = headers.insert(header::EXPIRES, HeaderValue::from_static("0"));
    } else if ext == "wasm" {
        let _ = headers.insert(
            header::CACHE_CONTROL,
            HeaderValue::from_static("public, max-age=31536000, immutable"),
        );
    } else if ext == "js" || ext == "mjs" {
        let _ = headers.insert(
            header::CACHE_CONTROL,
            HeaderValue::from_static("public, max-age=31536000, immutable"),
        );
    }

    // Single-range support (send semantics).
    let mut start: u64 = 0;
    let mut end: u64 = size.saturating_sub(1);
    let mut partial = false;
    if let Some(range) = range_header {
        if let Some(spec) = range.strip_prefix("bytes=") {
            let spec = spec.split(',').next().unwrap_or("").trim();
            if let Some((s, e)) = spec.split_once('-') {
                if s.is_empty() {
                    // Suffix range.
                    if let Ok(suffix) = e.parse::<u64>() {
                        start = size.saturating_sub(suffix);
                        partial = true;
                    }
                } else if let Ok(s0) = s.parse::<u64>() {
                    start = s0;
                    if e.is_empty() {
                        partial = true;
                    } else if let Ok(e0) = e.parse::<u64>() {
                        end = e0.min(size.saturating_sub(1));
                        partial = true;
                    }
                }
            }
        }
    }
    if start >= size && size > 0 {
        let mut response = Response::builder()
            .status(StatusCode::RANGE_NOT_SATISFIABLE)
            .body(Body::empty())
            .unwrap();
        response.headers_mut().insert(
            header::CONTENT_RANGE,
            HeaderValue::from_str(&format!("bytes */{size}")).unwrap(),
        );
        return response;
    }

    let length = if size == 0 { 0 } else { end - start + 1 };
    let _ = headers.insert(
        header::CONTENT_LENGTH,
        HeaderValue::from_str(&length.to_string()).unwrap(),
    );
    if partial {
        let _ = headers.insert(
            header::CONTENT_RANGE,
            HeaderValue::from_str(&format!("bytes {start}-{end}/{size}")).unwrap(),
        );
    }

    let status = if partial {
        StatusCode::PARTIAL_CONTENT
    } else {
        StatusCode::OK
    };

    if method == Method::HEAD {
        let mut response = Response::builder()
            .status(status)
            .body(Body::empty())
            .unwrap();
        for (k, v) in headers.iter() {
            response.headers_mut().insert(k.clone(), v.clone());
        }
        return response;
    }

    // Stream the file in <= 1 MiB chunks.
    let file = match tokio::fs::File::open(&serving_path).await {
        Ok(f) => f,
        Err(_) => return (StatusCode::NOT_FOUND, "Not Found").into_response(),
    };
    use tokio::io::AsyncSeekExt;
    let mut file = file;
    if file.seek(std::io::SeekFrom::Start(start)).await.is_err() {
        return (StatusCode::NOT_FOUND, "Not Found").into_response();
    }
    use tokio::io::AsyncReadExt;
    let stream = async_stream::stream! {
        let mut remaining = length;
        let mut buf = vec![0u8; READ_CHUNK];
        while remaining > 0 {
            let to_read = remaining.min(READ_CHUNK as u64) as usize;
            match file.read(&mut buf[..to_read]).await {
                Ok(0) => break,
                Ok(n) => {
                    remaining -= n as u64;
                    yield Ok::<Bytes, std::io::Error>(Bytes::copy_from_slice(&buf[..n]));
                }
                Err(e) => {
                    yield Err(e);
                    break;
                }
            }
        }
    };
    let body = Body::from_stream(stream.map(|r| r));
    let mut response = Response::builder().status(status).body(body).unwrap();
    for (k, v) in headers.iter() {
        response.headers_mut().insert(k.clone(), v.clone());
    }
    response
}


fn append_extension(path: &Path, ext: &str) -> PathBuf {
    let mut name = path.as_os_str().to_os_string();
    name.push(".");
    name.push(ext);
    PathBuf::from(name)
}

fn content_type_for(path: &Path) -> String {
    let ext = path
        .extension()
        .and_then(|e| e.to_str())
        .unwrap_or("")
        .to_lowercase();
    match ext.as_str() {
        "html" | "htm" => "text/html; charset=UTF-8",
        "js" | "mjs" => "application/javascript",
        "wasm" => "application/wasm",
        "css" => "text/css; charset=UTF-8",
        "json" | "map" => "application/json",
        "txt" => "text/plain; charset=UTF-8",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "svg" => "image/svg+xml",
        "ico" => "image/x-icon",
        "webp" => "image/webp",
        "woff2" => "font/woff2",
        "woff" => "font/woff",
        "ttf" => "font/ttf",
        "mp4" => "video/mp4",
        "webm" => "video/webm",
        "mpd" => "application/dash+xml",
        _ => "application/octet-stream",
    }
    .to_string()
}

/// True when the request path targets a room-sync WebSocket upgrade
/// (used by the auth middleware to mirror the Node raw-upgrade bypass).
pub fn is_ws_room_upgrade(path: &str, headers: &axum::http::HeaderMap) -> bool {
    let is_upgrade = headers
        .get(header::UPGRADE)
        .and_then(|v| v.to_str().ok())
        .map(|v| v.eq_ignore_ascii_case("websocket"))
        .unwrap_or(false)
        && headers
            .get(header::CONNECTION)
            .and_then(|v| v.to_str().ok())
            .map(|v| v.to_lowercase().contains("upgrade"))
            .unwrap_or(false);
    if !is_upgrade {
        return false;
    }
    if path == "/api/room/sync" {
        return true;
    }
    // /api/room/:roomId/sync
    let rest = match path.strip_prefix("/api/room/") {
        Some(r) => r,
        None => return false,
    };
    let Some(room_id) = rest.strip_suffix("/sync") else {
        return false;
    };
    !room_id.is_empty() && !room_id.contains('/')
}

#[allow(dead_code)]
fn component_check(p: &Path) -> bool {
    p.components().all(|c| !matches!(c, Component::ParentDir))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitize_rejects_and_clamps() {
        assert_eq!(sanitize_path("/a/b.js").as_deref(), Some("a/b.js"));
        assert_eq!(sanitize_path("/../etc/passwd").as_deref(), Some("etc/passwd"));
        assert_eq!(sanitize_path("/a/../../b").as_deref(), Some("b"));
        assert!(sanitize_path("/\0evil").is_none());
        assert_eq!(sanitize_path("/").as_deref(), Some(""));
    }

    #[test]
    fn content_types() {
        assert_eq!(
            content_type_for(Path::new("/x/index.html")),
            "text/html; charset=UTF-8"
        );
        assert_eq!(content_type_for(Path::new("/x/app.wasm")), "application/wasm");
        assert_eq!(
            content_type_for(Path::new("/x/app.js")),
            "application/javascript"
        );
        assert_eq!(
            content_type_for(Path::new("/x/style.css")),
            "text/css; charset=UTF-8"
        );
        assert_eq!(
            content_type_for(Path::new("/x/unknown.xyz")),
            "application/octet-stream"
        );
    }

    #[test]
    fn ws_room_upgrade_detection() {
        let mut headers = axum::http::HeaderMap::new();
        headers.insert(header::UPGRADE, HeaderValue::from_static("websocket"));
        headers.insert(header::CONNECTION, HeaderValue::from_static("Upgrade"));
        assert!(is_ws_room_upgrade("/api/room/abc/sync", &headers));
        assert!(is_ws_room_upgrade("/api/room/sync", &headers));
        assert!(!is_ws_room_upgrade("/api/room/list", &headers));
        assert!(!is_ws_room_upgrade("/api/yt/search", &headers));
        let mut plain = axum::http::HeaderMap::new();
        assert!(!is_ws_room_upgrade("/api/room/abc/sync", &plain));
    }

    #[tokio::test]
    async fn resolve_static_paths() {
        let tmp = tempfile::tempdir().unwrap();
        let root = tmp.path();
        std::fs::write(root.join("index.html"), b"<html>").unwrap();
        std::fs::create_dir_all(root.join("assets")).unwrap();
        std::fs::write(root.join("assets").join("app.wasm"), b"wasm").unwrap();

        let (p, is_index) = resolve_static_path(root, "/");
        assert!(is_index);
        assert!(p.unwrap().ends_with("index.html"));

        let (p, is_index) = resolve_static_path(root, "/assets/app.wasm");
        assert!(!is_index);
        assert!(p.unwrap().ends_with("app.wasm"));

        // Unknown SPA route → index.html.
        let (p, is_index) = resolve_static_path(root, "/some/client/route");
        assert!(is_index);
        assert!(p.unwrap().ends_with("index.html"));

        // Traversal clamps into root.
        let (p, _) = resolve_static_path(root, "/../../etc/passwd");
        assert!(p.unwrap().starts_with(root));
    }
}
