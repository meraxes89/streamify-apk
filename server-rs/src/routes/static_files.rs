//! Static delivery of the Compose-wasmJs client from `public/` (atomic
//! symlink to `bundles/<sha256>/`): precompressed `.br`/`.gz` negotiation,
//! `no-store` on index.html, `public, max-age=31536000, immutable` on
//! `.wasm`/`.js`, and SPA fallback to index.html. 1:1 port of the
//! @fastify/static + setNotFoundHandler combination in `server/src/app.js`.

use std::path::{Path, PathBuf};

use axum::body::Body;
use axum::extract::State;
use axum::http::{header, Request, StatusCode};
use axum::response::{IntoResponse, Response};
use bytes::Bytes;

use crate::state::SharedAppState;

/// Fallback handler: `/api/*` -> 404 JSON; everything else -> static file
/// or SPA index.html.
pub async fn fallback(State(state): State<SharedAppState>, req: Request<Body>) -> Response {
    let path = req.uri().path();
    if path.starts_with("/api/") {
        return (
            StatusCode::NOT_FOUND,
            axum::Json(serde_json::json!({ "error": "Not Found" })),
        )
            .into_response();
    }
    let accept_encoding = req
        .headers()
        .get(header::ACCEPT_ENCODING)
        .and_then(|v| v.to_str().ok())
        .unwrap_or("")
        .to_string();
    let is_head = req.method() == axum::http::Method::HEAD;
    serve_static(&state, path, &accept_encoding, is_head).await
}

/// Serve a path under the public root with precompression negotiation.
async fn serve_static(
    state: &SharedAppState,
    path: &str,
    accept_encoding: &str,
    is_head: bool,
) -> Response {
    let root = state.server_dir.join("public");
    let Some(relative) = sanitize_path(path) else {
        return index_fallback(state, is_head).await;
    };

    let target = root.join(relative);
    if !target.exists() {
        return index_fallback(state, is_head).await;
    }
    // Directory -> index.html inside it.
    let file_path = if target.is_dir() {
        target.join("index.html")
    } else {
        target
    };
    if !file_path.is_file() {
        return index_fallback(state, is_head).await;
    }

    // Precompression negotiation: br first, then gzip (matching
    // @fastify/static's preCompressed order).
    let br_path = sibling_with_suffix(&file_path, "br");
    let gz_path = sibling_with_suffix(&file_path, "gz");
    let (serve_path, content_encoding): (PathBuf, Option<&'static str>) =
        if accept_encoding.contains("br") && br_path.is_file() {
            (br_path, Some("br"))
        } else if accept_encoding.contains("gzip") && gz_path.is_file() {
            (gz_path, Some("gzip"))
        } else {
            (file_path.clone(), None)
        };

    let Ok(data) = tokio::fs::read(&serve_path).await else {
        return index_fallback(state, is_head).await;
    };

    // Content type & cache control keyed on the BASE name (foo.js.br ->
    // foo.js), mirroring @fastify/static's precompressed behavior.
    let base_name = file_path
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .unwrap_or_default();

    let content_type = content_type_for(&base_name);
    let cache_control = cache_control_for(&base_name);

    let mut builder = Response::builder()
        .status(StatusCode::OK)
        .header(header::CONTENT_TYPE, content_type)
        .header(header::CACHE_CONTROL, cache_control)
        .header(header::CONTENT_LENGTH, data.len().to_string());
    if let Some(encoding) = content_encoding {
        if let Ok(v) = header::HeaderValue::from_str(encoding) {
            builder = builder.header(header::CONTENT_ENCODING, v);
        }
    }
    if base_name == "index.html" {
        builder = builder
            .header("pragma", "no-cache")
            .header("expires", "0");
    }

    if is_head {
        return builder.body(Body::empty()).expect("static response");
    }
    builder
        .body(Body::from(Bytes::from(data)))
        .expect("static response")
}

/// `foo.js` -> `foo.js.br` sibling path.
fn sibling_with_suffix(path: &Path, suffix: &str) -> PathBuf {
    let name = path
        .file_name()
        .map(|n| n.to_string_lossy().to_string())
        .unwrap_or_default();
    let parent = path.parent().unwrap_or_else(|| Path::new("."));
    parent.join(format!("{}.{}", name, suffix))
}

async fn index_fallback(state: &SharedAppState, is_head: bool) -> Response {
    let index = state.server_dir.join("public").join("index.html");
    match tokio::fs::read(&index).await {
        Ok(data) => Response::builder()
            .status(StatusCode::OK)
            .header(header::CONTENT_TYPE, "text/html; charset=utf-8")
            .header(
                header::CACHE_CONTROL,
                "no-store, no-cache, must-revalidate, proxy-revalidate",
            )
            .header("pragma", "no-cache")
            .header("expires", "0")
            .header(header::CONTENT_LENGTH, data.len().to_string())
            .body(if is_head {
                Body::empty()
            } else {
                Body::from(Bytes::from(data))
            })
            .expect("static response"),
        Err(_) => Response::builder()
            .status(StatusCode::NOT_FOUND)
            .header(header::CONTENT_TYPE, "text/plain; charset=utf-8")
            .body(Body::from("Not Found"))
            .expect("static response"),
    }
}

/// Reject `..` traversal; return the sanitized relative path.
fn sanitize_path(path: &str) -> Option<String> {
    let mut parts: Vec<&str> = Vec::new();
    // Split on both separators so `..\..\x` cannot traverse out on Windows.
    for component in path.split(['/', '\\']) {
        match component {
            "" | "." => {}
            ".." => return None,
            other => parts.push(other),
        }
    }
    if parts.is_empty() {
        None
    } else {
        Some(parts.join("/"))
    }
}

fn content_type_for(name: &str) -> &'static str {
    let lower = name.to_lowercase();
    let ext = lower.rsplit('.').next().unwrap_or("");
    match ext {
        "html" | "htm" => "text/html; charset=utf-8",
        "js" | "mjs" => "application/javascript",
        "css" => "text/css",
        "json" | "map" => "application/json",
        "wasm" => "application/wasm",
        "png" => "image/png",
        "jpg" | "jpeg" => "image/jpeg",
        "gif" => "image/gif",
        "svg" => "image/svg+xml",
        "webp" => "image/webp",
        "ico" => "image/x-icon",
        "woff" => "font/woff",
        "woff2" => "font/woff2",
        "ttf" => "font/ttf",
        "otf" => "font/otf",
        "mp4" => "video/mp4",
        "webm" => "video/webm",
        "mp3" => "audio/mpeg",
        "ogg" => "audio/ogg",
        "txt" => "text/plain; charset=utf-8",
        "xml" => "application/xml",
        "pdf" => "application/pdf",
        _ => "application/octet-stream",
    }
}

fn cache_control_for(name: &str) -> &'static str {
    let lower = name.to_lowercase();
    if lower.ends_with("index.html") {
        "no-store, no-cache, must-revalidate, proxy-revalidate"
    } else if lower.ends_with(".wasm") || lower.ends_with(".js") {
        "public, max-age=31536000, immutable"
    } else {
        "public, max-age=0"
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sanitizes_traversal() {
        assert_eq!(sanitize_path("/assets/app.js"), Some("assets/app.js".into()));
        assert_eq!(sanitize_path("/"), None);
        assert_eq!(sanitize_path("/../etc/passwd"), None);
        assert_eq!(sanitize_path("/a/../../b"), None);
        assert_eq!(sanitize_path("/./a//b/"), Some("a/b".into()));
    }

    #[test]
    fn sibling_suffix_paths() {
        let p = Path::new("/srv/public/app.js");
        assert_eq!(sibling_with_suffix(p, "br"), PathBuf::from("/srv/public/app.js.br"));
        assert_eq!(sibling_with_suffix(p, "gz"), PathBuf::from("/srv/public/app.js.gz"));
    }

    #[test]
    fn content_types() {
        assert_eq!(content_type_for("app.wasm"), "application/wasm");
        assert_eq!(content_type_for("index.html"), "text/html; charset=utf-8");
        assert_eq!(content_type_for("bundle.js"), "application/javascript");
        assert_eq!(content_type_for("unknown.xyz"), "application/octet-stream");
    }

    #[test]
    fn cache_controls() {
        assert_eq!(
            cache_control_for("index.html"),
            "no-store, no-cache, must-revalidate, proxy-revalidate"
        );
        assert_eq!(
            cache_control_for("app.wasm"),
            "public, max-age=31536000, immutable"
        );
        assert_eq!(
            cache_control_for("app.js"),
            "public, max-age=31536000, immutable"
        );
    }
}
