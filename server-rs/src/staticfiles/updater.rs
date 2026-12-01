//! Port of `server/scripts/update-bundle.mjs` — the background bundle
//! updater.
//!
//! 1. Single-flight lockfile.
//! 2. GitHub Releases resolution: zero-auth static CDN path
//!    (`releases/latest/download/SHA256SUMS`) first, Releases API
//!    (with ETag conditional requests) second, local composeApp build
//!    auto-seeding last.
//! 3. Zip download with SHA-256 verification against `SHA256SUMS`.
//! 4. Safe extraction (zip-slip guard) + WASM-magic + Merkle gate.
//! 5. Atomic publish into `bundles/<sha256>/` + symlink flip.
//! 6. GC keeping the last 3 bundles (never current/previous).

use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};

use super::bundle_gate;
use super::zip;

pub const REPO_OWNER: &str = "meraxes89";
pub const REPO_NAME: &str = "streamify-apk";

pub const RELEASES_API: &str = "https://api.github.com/repos/meraxes89/streamify-apk/releases";
pub const LATEST_DOWNLOAD_BASE: &str =
    "https://github.com/meraxes89/streamify-apk/releases/latest/download";

const REQUEST_TIMEOUT_SECS: u64 = 30;
const MAX_REDIRECTS: usize = 5;

/// Parse a semantic version tag (e.g. `v1.0.2-beta`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SemVer {
    pub major: u64,
    pub minor: u64,
    pub patch: u64,
    pub prerelease: String,
}

pub fn parse_sem_ver(tag: &str) -> SemVer {
    if tag.is_empty() {
        return SemVer {
            major: 0,
            minor: 0,
            patch: 0,
            prerelease: String::new(),
        };
    }
    let clean = tag.trim().trim_start_matches('v');
    let (v_part, prerelease) = match clean.split_once('-') {
        Some((v, pre)) => (v, pre.to_string()),
        None => (clean, String::new()),
    };
    let mut nums = v_part.split('.');
    let major = nums.next().and_then(|n| n.parse().ok()).unwrap_or(0);
    let minor = nums.next().and_then(|n| n.parse().ok()).unwrap_or(0);
    let patch = nums.next().and_then(|n| n.parse().ok()).unwrap_or(0);
    SemVer {
        major,
        minor,
        patch,
        prerelease,
    }
}

/// Compare two semver tags: > 0 if a > b. Non-prereleases rank higher
/// than prereleases of the same version.
pub fn compare_sem_ver(a: &str, b: &str) -> std::cmp::Ordering {
    let va = parse_sem_ver(a);
    let vb = parse_sem_ver(b);
    let core = va
        .major
        .cmp(&vb.major)
        .then(va.minor.cmp(&vb.minor))
        .then(va.patch.cmp(&vb.patch));
    if core != std::cmp::Ordering::Equal {
        return core;
    }
    match (va.prerelease.is_empty(), vb.prerelease.is_empty()) {
        (true, false) => std::cmp::Ordering::Greater,
        (false, true) => std::cmp::Ordering::Less,
        (false, false) => natural_cmp(&va.prerelease, &vb.prerelease),
        (true, true) => std::cmp::Ordering::Equal,
    }
}

/// Numeric-aware string comparison (approximates
/// `localeCompare(…, { numeric: true })`).
fn natural_cmp(a: &str, b: &str) -> std::cmp::Ordering {
    let mut ai = a.char_indices().peekable();
    let mut bi = b.char_indices().peekable();
    loop {
        match (ai.peek(), bi.peek()) {
            (None, None) => return std::cmp::Ordering::Equal,
            (None, Some(_)) => return std::cmp::Ordering::Less,
            (Some(_), None) => return std::cmp::Ordering::Greater,
            (Some(&(ia, ca)), Some(&(ib, cb))) => {
                if ca.is_ascii_digit() && cb.is_ascii_digit() {
                    let na: String = {
                        let mut s = String::new();
                        while let Some(&(_, c)) = ai.peek() {
                            if c.is_ascii_digit() {
                                s.push(c);
                                ai.next();
                            } else {
                                break;
                            }
                        }
                        s
                    };
                    let nb: String = {
                        let mut s = String::new();
                        while let Some(&(_, c)) = bi.peek() {
                            if c.is_ascii_digit() {
                                s.push(c);
                                bi.next();
                            } else {
                                break;
                            }
                        }
                        s
                    };
                    let na_trim = na.trim_start_matches('0');
                    let nb_trim = nb.trim_start_matches('0');
                    let ord = na_trim
                        .len()
                        .cmp(&nb_trim.len())
                        .then(na_trim.cmp(nb_trim));
                    if ord != std::cmp::Ordering::Equal {
                        return ord;
                    }
                    let _ = (ia, ib);
                } else {
                    let ord = ca.cmp(&cb);
                    if ord != std::cmp::Ordering::Equal {
                        return ord;
                    }
                    ai.next();
                    bi.next();
                }
            }
        }
    }
}

/// Resolves a GitHub token from the environment or `gh` CLI config.
pub fn resolve_github_token() -> Option<String> {
    if let Ok(token) = std::env::var("GITHUB_TOKEN") {
        if !token.is_empty() {
            return Some(token);
        }
    }
    if let Ok(token) = std::env::var("GH_TOKEN") {
        if !token.is_empty() {
            return Some(token);
        }
    }
    // ~/.config/gh/hosts.yml → oauth_token: …
    let home = std::env::var("HOME").ok()?;
    let hosts_path = Path::new(&home).join(".config/gh/hosts.yml");
    let content = std::fs::read_to_string(hosts_path).ok()?;
    let re = regex::Regex::new(r"oauth_token:\s*([^\s\r\n]+)").ok()?;
    re.captures(&content)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
}

pub struct FetchResult {
    pub status: u16,
    pub etag: Option<String>,
    pub buffer: Option<bytes::Bytes>,
    pub redirect_locations: Vec<String>,
}

/// Manual redirect-following fetch that never leaks the GitHub token to
/// non-GitHub redirect targets (port of the Node `fetchBuffer`).
pub async fn fetch_buffer(
    http: &reqwest::Client,
    url: &str,
    headers: Vec<(String, String)>,
) -> Result<FetchResult, String> {
    let mut current = url.to_string();
    let mut extra_headers = headers;
    let mut redirects: Vec<String> = Vec::new();
    for _ in 0..=MAX_REDIRECTS {
        let parsed = url::Url::parse(&current).map_err(|e| e.to_string())?;
        let is_github = parsed.host_str() == Some("api.github.com")
            || parsed.host_str() == Some("github.com");
        let mut req = http.get(&current).timeout(std::time::Duration::from_secs(
            REQUEST_TIMEOUT_SECS,
        ));
        for (k, v) in &extra_headers {
            if k.eq_ignore_ascii_case("authorization") && !is_github {
                continue; // never leak auth to external hosts
            }
            req = req.header(k, v);
        }
        if let Some(token) = resolve_github_token() {
            if is_github
                && !extra_headers
                    .iter()
                    .any(|(k, _)| k.eq_ignore_ascii_case("authorization"))
            {
                req = req.bearer_auth(token);
            }
        }
        let res = req.send().await.map_err(|e| e.to_string())?;
        let status = res.status().as_u16();
        if (300..400).contains(&status) {
            let location = res
                .headers()
                .get("location")
                .and_then(|v| v.to_str().ok())
                .unwrap_or("")
                .to_string();
            if location.is_empty() {
                return Err(format!("HTTP error {status} fetching {current}"));
            }
            let next = url::Url::parse(&location)
                .or_else(|_| parsed.join(&location))
                .map_err(|e| e.to_string())?;
            redirects.push(next.to_string());
            current = next.to_string();
            // Strip auth headers when redirected off GitHub (e.g. S3).
            if next.host_str() != Some("api.github.com") && next.host_str() != Some("github.com") {
                extra_headers.retain(|(k, _)| !k.eq_ignore_ascii_case("authorization"));
            }
            continue;
        }
        if status == 304 {
            return Ok(FetchResult {
                status,
                etag: res
                    .headers()
                    .get("etag")
                    .and_then(|v| v.to_str().ok())
                    .map(str::to_string),
                buffer: None,
                redirect_locations: redirects,
            });
        }
        if status != 200 {
            return Err(format!("HTTP error {status} fetching {current}"));
        }
        let etag = res
            .headers()
            .get("etag")
            .and_then(|v| v.to_str().ok())
            .map(str::to_string);
        let buffer = res.bytes().await.map_err(|e| e.to_string())?;
        return Ok(FetchResult {
            status,
            etag,
            buffer: Some(buffer),
            redirect_locations: redirects,
        });
    }
    Err("Too many redirects".to_string())
}

/// Cryptographically verifies an Ed25519 signature over manifest data
/// using the pinned public key (`pubkey.pem` holds a raw 32-byte
/// Ed25519 key inside a standard SPKI PEM envelope).
pub fn verify_manifest_signature(manifest_data: &[u8], signature_b64: &str, pubkey_pem: &str) -> bool {
    use ed25519_dalek::{Signature, Verifier, VerifyingKey};

    let Ok(raw_key) = parse_pem_public_key(pubkey_pem) else {
        return false;
    };
    // Ed25519 SPKI body = 12-byte ASN.1 header + 32-byte raw key; a bare
    // 32-byte body is also accepted.
    let key_bytes: [u8; 32] = match raw_key.len() {
        44 => {
            let mut out = [0u8; 32];
            out.copy_from_slice(&raw_key[12..44]);
            out
        }
        32 => {
            let mut out = [0u8; 32];
            out.copy_from_slice(&raw_key);
            out
        }
        _ => return false,
    };
    let Ok(verifying_key) = VerifyingKey::from_bytes(&key_bytes) else {
        return false;
    };
    use base64::Engine;
    let Ok(sig_bytes) = base64::engine::general_purpose::STANDARD.decode(signature_b64) else {
        return false;
    };
    let Ok(signature) = Signature::from_slice(&sig_bytes) else {
        return false;
    };
    verifying_key.verify(manifest_data, &signature).is_ok()
}

/// Extract the raw key bytes from a PEM PUBLIC KEY block. For Ed25519 the
/// SPKI body is 44 bytes (12-byte ASN.1 header + 32-byte key); we accept
/// both the full SPKI and a bare 32-byte body.
pub fn parse_pem_public_key(pem: &str) -> Result<Vec<u8>, String> {
    let mut b64 = String::with_capacity(pem.len());
    let mut in_block = false;
    for line in pem.lines() {
        let line = line.trim();
        if line.starts_with("-----BEGIN") {
            in_block = true;
            continue;
        }
        if line.starts_with("-----END") {
            break;
        }
        if in_block && !line.is_empty() {
            b64.push_str(line);
        }
    }
    if b64.is_empty() {
        return Err("no PEM body found".to_string());
    }
    use base64::Engine;
    base64::engine::general_purpose::STANDARD
        .decode(b64.as_bytes())
        .map_err(|e| e.to_string())
}

fn hex_sha256(data: &[u8]) -> String {
    hex::encode(Sha256::digest(data))
}

/// The state file layout of a server dir.
pub struct UpdateDirs {
    pub state_dir: PathBuf,
    pub cache_dir: PathBuf,
    pub bundles_dir: PathBuf,
    pub public_link: PathBuf,
    pub manifest_file: PathBuf,
    pub pubkey_file: PathBuf,
}

impl UpdateDirs {
    pub fn new(server_dir: &Path) -> Self {
        Self {
            state_dir: server_dir.join(".state"),
            cache_dir: server_dir.join(".cache"),
            bundles_dir: server_dir.join("bundles"),
            public_link: server_dir.join("public"),
            manifest_file: server_dir.join(".state/manifest.json"),
            pubkey_file: server_dir.join("pubkey.pem"),
        }
    }
}

/// Acquire the single-flight update lock (O_EXCL create).
pub fn acquire_update_lock(state_dir: &Path) -> Option<std::fs::File> {
    let _ = std::fs::create_dir_all(state_dir);
    match std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(state_dir.join("update.lock"))
    {
        Ok(mut file) => {
            use std::io::Write;
            let _ = writeln!(file, "{}", std::process::id());
            Some(file)
        }
        Err(e) if e.kind() == std::io::ErrorKind::AlreadyExists => None, // lock held
        Err(_) => None,
    }
}

pub fn release_update_lock(state_dir: &Path, lock: Option<std::fs::File>) {
    drop(lock);
    let _ = std::fs::remove_file(state_dir.join("update.lock"));
}

#[derive(Debug, Clone, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct UpdateStatus {
    pub status: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub hash: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub tag: Option<String>,
}

impl UpdateStatus {
    fn simple(status: &str) -> Self {
        Self {
            status: status.to_string(),
            hash: None,
            tag: None,
        }
    }
}

/// Core background update worker (port of `runBundleUpdate`).
pub async fn run_bundle_update(
    http: reqwest::Client,
    server_dir: &Path,
    force: bool,
    target_tag: Option<&str>,
) -> UpdateStatus {
    let dirs = UpdateDirs::new(server_dir);
    let lock = acquire_update_lock(&dirs.state_dir);
    if lock.is_none() {
        println!("[update-bundle] Another update process is currently active. Skipping.");
        return UpdateStatus::simple("locked");
    }

    let result = run_bundle_update_locked(&http, &dirs, force, target_tag).await;
    release_update_lock(&dirs.state_dir, lock);
    match result {
        Ok(status) => status,
        Err(err) => {
            eprintln!("[update-bundle] Error: {err}");
            UpdateStatus::simple("error")
        }
    }
}

async fn run_bundle_update_locked(
    http: &reqwest::Client,
    dirs: &UpdateDirs,
    force: bool,
    target_tag: Option<&str>,
) -> Result<UpdateStatus, String> {
    let _ = std::fs::create_dir_all(&dirs.state_dir);
    let _ = std::fs::create_dir_all(&dirs.cache_dir);
    let _ = std::fs::create_dir_all(&dirs.bundles_dir);

    let mut local_manifest = serde_json::json!({
        "channel": "beta", "current": null, "previous": null, "etag": null
    });
    if let Ok(raw) = std::fs::read_to_string(&dirs.manifest_file) {
        if let Ok(parsed) = serde_json::from_str::<serde_json::Value>(&raw) {
            local_manifest = parsed;
        }
    }

    let mut target_release_tag: Option<String> = None;
    let mut expected_hash: Option<String> = None;
    let mut download_url: Option<String> = None;
    let mut release_etag: Option<String> = None;

    // Step 1: zero-auth static CDN resolution (production default).
    if target_tag.is_none() {
        if let Ok(sums) = fetch_buffer(
            http,
            &format!("{LATEST_DOWNLOAD_BASE}/SHA256SUMS"),
            Vec::new(),
        )
        .await
        {
            if sums.status == 200 {
                if let Some(buffer) = &sums.buffer {
                    for line in String::from_utf8_lossy(buffer).split('\n') {
                        if line.contains("web-wasm") && line.ends_with(".zip") {
                            expected_hash = line
                                .trim()
                                .split_whitespace()
                                .next()
                                .map(str::to_string);
                            break;
                        }
                    }
                }
                for loc in &sums.redirect_locations {
                    // /releases/download/{tag}/...
                    let re = regex::Regex::new(r"/releases/download/([^/]+)/").unwrap();
                    if let Some(m) = re.captures(loc) {
                        target_release_tag = Some(m.get(1).unwrap().as_str().to_string());
                        break;
                    }
                }
                download_url = Some(format!("{LATEST_DOWNLOAD_BASE}/Streamify-main-web-wasm.zip"));
                release_etag = sums.etag;
            }
        }
    }

    // Step 2: GitHub Releases API (SemVer sorting, strict draft filter).
    if download_url.is_none() {
        let mut headers = Vec::new();
        if let (Some(etag), false) = (
            local_manifest.get("etag").and_then(|v| v.as_str()).map(str::to_string),
            force,
        ) {
            headers.push(("If-None-Match".to_string(), etag));
        }
        match fetch_buffer(http, RELEASES_API, headers).await {
            Ok(release_res) if release_res.status == 304 => {
                println!("[update-bundle] Manifest unmodified (304 Not Modified). Bundle is up to date.");
                return Ok(UpdateStatus::simple("up-to-date"));
            }
            Ok(release_res) if release_res.status == 200 => {
                let releases: Vec<serde_json::Value> = release_res
                    .buffer
                    .as_ref()
                    .map(|b| serde_json::from_slice(b))
                    .transpose()
                    .map_err(|e| e.to_string())?
                    .unwrap_or_default();

                if !releases.is_empty() {
                    let mut non_draft: Vec<&serde_json::Value> =
                        releases.iter().filter(|r| !r.get("draft").and_then(|d| d.as_bool()).unwrap_or(false)).collect();
                    non_draft.sort_by(|a, b| {
                        let ta = a.get("tag_name").and_then(|t| t.as_str()).unwrap_or("");
                        let tb = b.get("tag_name").and_then(|t| t.as_str()).unwrap_or("");
                        compare_sem_ver(tb, ta)
                    });

                    let selected = match target_tag {
                        Some(tag) => releases
                            .iter()
                            .find(|r| r.get("tag_name").and_then(|t| t.as_str()) == Some(tag)),
                        None => non_draft.first().copied().or_else(|| releases.first()),
                    };

                    if let Some(selected) = selected {
                        target_release_tag = selected
                            .get("tag_name")
                            .and_then(|t| t.as_str())
                            .map(str::to_string);
                        release_etag = release_res.etag;

                        let assets = selected.get("assets").and_then(|a| a.as_array()).cloned().unwrap_or_default();
                        let wasm_asset = assets.iter().find(|a| {
                            let name = a.get("name").and_then(|n| n.as_str()).unwrap_or("");
                            name.contains("web-wasm") && name.ends_with(".zip")
                        });
                        let checksums_asset = assets
                            .iter()
                            .find(|a| a.get("name").and_then(|n| n.as_str()) == Some("SHA256SUMS"));

                        if let Some(wasm_asset) = wasm_asset {
                            let browser_download = wasm_asset
                                .get("browser_download_url")
                                .and_then(|u| u.as_str())
                                .map(str::to_string);
                            download_url = browser_download;

                            if let Some(checksums_asset) = checksums_asset {
                                let checksum_url = checksums_asset
                                    .get("browser_download_url")
                                    .and_then(|u| u.as_str())
                                    .map(str::to_string);
                                if let Some(checksum_url) = checksum_url {
                                    if let Ok(sums) =
                                        fetch_buffer(http, &checksum_url, Vec::new()).await
                                    {
                                        if sums.status == 200 {
                                            let asset_name = wasm_asset
                                                .get("name")
                                                .and_then(|n| n.as_str())
                                                .unwrap_or("");
                                            if let Some(buffer) = &sums.buffer {
                                                for line in
                                                    String::from_utf8_lossy(buffer).split('\n')
                                                {
                                                    if line.contains(asset_name) {
                                                        expected_hash = line
                                                            .trim()
                                                            .split_whitespace()
                                                            .next()
                                                            .map(str::to_string);
                                                        break;
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Ok(_) => {}
            Err(err) => {
                println!(
                    "[update-bundle] Network probe failed ({err}). Maintaining offline operation."
                );
            }
        }
    }

    // Step 3: local composeApp build auto-seeding.
    if download_url.is_none() {
        let local_build_dir = dirs
            .bundles_dir
            .join("../../composeApp/build/dist/wasmJs/productionExecutable");
        let local_build_dir = normalize(&local_build_dir);
        if local_build_dir.exists()
            && bundle_gate::verify_wasm_magic(&local_build_dir)
            && bundle_gate::verify_merkle(&local_build_dir, None)
        {
            println!("[update-bundle] Auto-seeding bundle from local composeApp build...");
            let (root_hash, _) = bundle_gate::generate_bundle_manifest(&local_build_dir)
                .map_err(|e| e.to_string())?;
            let target_dir = dirs.bundles_dir.join(&root_hash);
            if !target_dir.exists() {
                copy_dir(&local_build_dir, &target_dir)?;
            }
            bundle_gate::atomic_symlink(&dirs.public_link, &target_dir)?;
            write_manifest_field(&dirs, "current", serde_json::Value::String(root_hash.clone()));
            write_manifest_field(
                &dirs,
                "updatedAt",
                serde_json::Value::String(crate::util::iso8601_now()),
            );
            return Ok(UpdateStatus {
                status: "seeded-local".to_string(),
                hash: Some(root_hash),
                tag: None,
            });
        }
        return Ok(UpdateStatus::simple("offline"));
    }

    let download_url = download_url.unwrap();

    // Already running this bundle?
    let current = local_manifest
        .get("current")
        .and_then(|v| v.as_str())
        .map(str::to_string);
    if !force {
        if let (Some(current), Some(expected)) = (&current, &expected_hash) {
            if current == expected {
                println!(
                    "[update-bundle] Bundle already installed and verified ({}).",
                    &expected[..12.min(expected.len())]
                );
                return Ok(UpdateStatus {
                    status: "up-to-date".to_string(),
                    hash: Some(expected.clone()),
                    tag: None,
                });
            }
        }
    }

    println!("[update-bundle] Downloading new WASM bundle ({download_url})...");
    let zip_res = fetch_buffer(http, &download_url, Vec::new())
        .await
        .map_err(|err| format!("Failed to download WASM archive from {download_url}: {err}"))?;
    if zip_res.status != 200 {
        return Err(format!("Failed to download WASM archive from {download_url}"));
    }
    let zip_buffer = zip_res
        .buffer
        .ok_or_else(|| "Empty download".to_string())?;

    let actual_zip_hash = hex_sha256(&zip_buffer);
    if let Some(expected) = &expected_hash {
        if &actual_zip_hash != expected {
            return Err(format!(
                "Integrity mismatch! Expected {expected}, got {actual_zip_hash}"
            ));
        }
    }

    let bundle_hash = actual_zip_hash;
    let stage_dir = dirs.cache_dir.join(format!("stage-{bundle_hash}"));
    let _ = std::fs::remove_dir_all(&stage_dir);
    std::fs::create_dir_all(&stage_dir).map_err(|e| e.to_string())?;

    // Step 4: extract to staging with the zip-slip guard.
    println!("[update-bundle] Extracting and verifying staging bundle...");
    zip::extract_zip_safe(&zip_buffer, &stage_dir)?;

    // Step 5: verify WASM magic bytes + generate/verify the Merkle tree.
    if !bundle_gate::verify_wasm_magic(&stage_dir) {
        return Err(
            "[update-bundle] Extracted bundle failed WASM magic byte verification! Aborting."
                .to_string(),
        );
    }
    bundle_gate::generate_bundle_manifest(&stage_dir)?;
    if !bundle_gate::verify_merkle(&stage_dir, None) {
        return Err(
            "[update-bundle] Extracted bundle failed Merkle integrity verification! Aborting."
                .to_string(),
        );
    }

    // Step 6: atomic publish into the content-addressed immutable dir.
    let target_dir = dirs.bundles_dir.join(&bundle_hash);
    if target_dir.exists() {
        let _ = std::fs::remove_dir_all(&target_dir);
    }
    std::fs::rename(&stage_dir, &target_dir).map_err(|e| e.to_string())?;

    bundle_gate::atomic_symlink(&dirs.public_link, &target_dir)?;

    // Update the manifest state outside the served root.
    write_manifest_field(&dirs, "previous", serde_json::Value::String(current.unwrap_or_default()));
    write_manifest_field(
        &dirs,
        "current",
        serde_json::Value::String(bundle_hash.clone()),
    );
    write_manifest_field(
        &dirs,
        "etag",
        release_etag
            .clone()
            .map(serde_json::Value::String)
            .unwrap_or(serde_json::Value::Null),
    );
    write_manifest_field(
        &dirs,
        "updatedAt",
        serde_json::Value::String(crate::util::iso8601_now()),
    );
    write_manifest_field(
        &dirs,
        "releaseTag",
        target_release_tag
            .clone()
            .map(serde_json::Value::String)
            .unwrap_or(serde_json::Value::Null),
    );

    println!(
        "[update-bundle] Successfully updated and atomically mounted bundle: {}",
        &bundle_hash[..12.min(bundle_hash.len())]
    );

    // Step 7: GC old bundles (keep 3).
    gc_bundles(&dirs.bundles_dir, &dirs.manifest_file, 3);

    Ok(UpdateStatus {
        status: "updated".to_string(),
        hash: Some(bundle_hash),
        tag: target_release_tag,
    })
}

fn normalize(p: &Path) -> PathBuf {
    // Purely lexical normalization for the `../../` composition above.
    let mut out = PathBuf::new();
    for c in p.components() {
        match c {
            std::path::Component::ParentDir => {
                out.pop();
            }
            std::path::Component::CurDir => {}
            other => out.push(other.as_os_str()),
        }
    }
    out
}

/// Retains the N most recent bundles and cleans up unreferenced
/// directories (never the active current/previous).
pub fn gc_bundles(bundles_dir: &Path, manifest_file: &Path, keep_count: usize) {
    let result = (|| -> Result<(), String> {
        if !bundles_dir.exists() {
            return Ok(());
        }
        let mut local_manifest = serde_json::json!({ "current": null, "previous": null });
        if let Ok(raw) = std::fs::read_to_string(manifest_file) {
            if let Ok(parsed) = serde_json::from_str::<serde_json::Value>(&raw) {
                local_manifest = parsed;
            }
        }
        let current = local_manifest.get("current").and_then(|v| v.as_str()).unwrap_or("");
        let previous = local_manifest.get("previous").and_then(|v| v.as_str()).unwrap_or("");

        let mut entries: Vec<(String, PathBuf, std::time::SystemTime)> = Vec::new();
        for ent in std::fs::read_dir(bundles_dir).map_err(|e| e.to_string())?.flatten() {
            if ent.file_type().map(|t| t.is_dir()).unwrap_or(false) {
                let full = ent.path();
                let mtime = full
                    .metadata()
                    .and_then(|m| m.modified())
                    .unwrap_or(std::time::UNIX_EPOCH);
                entries.push((ent.file_name().to_string_lossy().to_string(), full, mtime));
            }
        }
        entries.sort_by(|a, b| b.2.cmp(&a.2));

        for (i, (name, full, _)) in entries.iter().enumerate() {
            if i >= keep_count {
                if name != current && name != previous {
                    println!("[update-bundle] GC removing old bundle: {}", &name[..12.min(name.len())]);
                    let _ = std::fs::remove_dir_all(full);
                }
            }
        }
        Ok(())
    })();
    if let Err(err) = result {
        println!("[update-bundle] Bundle GC warning: {err}");
    }
}

fn write_manifest_field(dirs: &UpdateDirs, key: &str, value: serde_json::Value) {
    let mut manifest = serde_json::json!({});
    if let Ok(raw) = std::fs::read_to_string(&dirs.manifest_file) {
        if let Ok(parsed) = serde_json::from_str::<serde_json::Value>(&raw) {
            manifest = parsed;
        }
    }
    manifest[key] = value;
    let _ = std::fs::write(
        &dirs.manifest_file,
        serde_json::to_string_pretty(&manifest).unwrap_or_default(),
    );
}

fn copy_dir(src: &Path, dst: &Path) -> Result<(), String> {
    std::fs::create_dir_all(dst).map_err(|e| e.to_string())?;
    for ent in std::fs::read_dir(src).map_err(|e| e.to_string())?.flatten() {
        let from = ent.path();
        let to = dst.join(ent.file_name());
        if ent.file_type().map(|t| t.is_dir()).unwrap_or(false) {
            copy_dir(&from, &to)?;
        } else {
            std::fs::copy(&from, &to).map_err(|e| e.to_string())?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn semver_parsing_and_ordering() {
        assert_eq!(parse_sem_ver("v1.2.3"), SemVer { major: 1, minor: 2, patch: 3, prerelease: String::new() });
        assert_eq!(parse_sem_ver("1.0.2-beta.1").prerelease, "beta.1");
        assert_eq!(parse_sem_ver(""), parse_sem_ver("v0"));

        assert_eq!(compare_sem_ver("v1.0.0", "v1.0.0"), std::cmp::Ordering::Equal);
        assert_eq!(compare_sem_ver("v2.0.0", "v1.9.9"), std::cmp::Ordering::Greater);
        assert_eq!(compare_sem_ver("v1.0.0", "v1.0.1"), std::cmp::Ordering::Less);
        // Non-prerelease outranks prerelease.
        assert_eq!(compare_sem_ver("v1.0.0", "v1.0.0-beta"), std::cmp::Ordering::Greater);
        assert_eq!(compare_sem_ver("v1.0.0-beta", "v1.0.0"), std::cmp::Ordering::Less);
        // Numeric prerelease comparison.
        assert_eq!(compare_sem_ver("v1.0.0-beta.2", "v1.0.0-beta.10"), std::cmp::Ordering::Less);
    }

    #[test]
    fn natural_cmp_numeric() {
        assert_eq!(natural_cmp("beta.2", "beta.10"), std::cmp::Ordering::Less);
        assert_eq!(natural_cmp("beta.10", "beta.2"), std::cmp::Ordering::Greater);
        assert_eq!(natural_cmp("abc", "abc"), std::cmp::Ordering::Equal);
        assert_eq!(natural_cmp("a1b", "a1b"), std::cmp::Ordering::Equal);
    }

    #[test]
    fn pem_parsing() {
        let pem = "-----BEGIN PUBLIC KEY-----\nMCowBQYDK2VwAyEAuOdVK1eCRnUvR1jO8OAQSrsimMSGuEGgs0iHLPr36F0=\n-----END PUBLIC KEY-----\n";
        let key = parse_pem_public_key(pem).unwrap();
        assert_eq!(key.len(), 44);
        // Raw 32-byte form also accepted.
        assert_eq!(&key[12..].len(), &32);
    }

    #[test]
    fn verify_signature_round_trip() {
        use ed25519_dalek::{Signer, SigningKey, VerifyingKey};
        use base64::Engine;
        let signing = SigningKey::from([42u8; 32]);
        let verifying = VerifyingKey::from(&signing);
        let spki_header = [
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
        ];
        let mut der = spki_header.to_vec();
        der.extend_from_slice(verifying.as_bytes());
        let pem = format!(
            "-----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n",
            base64::engine::general_purpose::STANDARD.encode(&der)
        );

        let message = b"manifest-bytes";
        let signature = signing.sign(message);
        let sig_b64 = base64::engine::general_purpose::STANDARD.encode(signature.to_bytes());

        assert!(verify_manifest_signature(message, &sig_b64, &pem));
        // Tampered payload fails.
        assert!(!verify_manifest_signature(b"manifest-bytes-tampered", &sig_b64, &pem));
        // Corrupted signature fails.
        let mut bad = signature.to_bytes().to_vec();
        bad[0] ^= 0xFF;
        let bad_b64 = base64::engine::general_purpose::STANDARD.encode(bad);
        assert!(!verify_manifest_signature(message, &bad_b64, &pem));
    }

    #[tokio::test]
    async fn update_lock_is_single_flight() {
        let tmp = tempfile::tempdir().unwrap();
        let state = tmp.path().join(".state");
        let lock1 = acquire_update_lock(&state);
        assert!(lock1.is_some());
        let lock2 = acquire_update_lock(&state);
        assert!(lock2.is_none());
        release_update_lock(&state, lock1);
        let lock3 = acquire_update_lock(&state);
        assert!(lock3.is_some());
        release_update_lock(&state, lock3);
    }

    #[test]
    fn gc_keeps_recent_and_pinned() {
        let tmp = tempfile::tempdir().unwrap();
        let bundles = tmp.path().join("bundles");
        std::fs::create_dir_all(&bundles).unwrap();
        let manifest_file = tmp.path().join("manifest.json");
        // Five bundles; 'aaa' is current, 'bbb' is previous.
        for (name, age_secs) in [
            ("aaa", 5),
            ("bbb", 4),
            ("ccc", 3),
            ("ddd", 2),
            ("eee", 1),
        ] {
            let dir = bundles.join(name);
            std::fs::create_dir_all(&dir).unwrap();
            std::fs::write(dir.join("x"), b"x").unwrap();
            // Set a distinct mtime on the directory (gc sorts dirs).
            let t = std::time::SystemTime::now() - std::time::Duration::from_secs(age_secs * 60);
            let f = std::fs::File::options().read(true).open(&dir).unwrap();
            f.set_modified(t).unwrap();
        }
        std::fs::write(
            &manifest_file,
            serde_json::json!({ "current": "aaa", "previous": "bbb" }).to_string(),
        )
        .unwrap();
        gc_bundles(&bundles, &manifest_file, 3);
        let mut remaining: Vec<String> = std::fs::read_dir(&bundles)
            .unwrap()
            .flatten()
            .map(|e| e.file_name().to_string_lossy().to_string())
            .collect();
        remaining.sort();
        // eee (newest), ddd, ccc + pinned aaa (older) + bbb survive.
        assert!(remaining.contains(&"eee".to_string()));
        assert!(remaining.contains(&"ddd".to_string()));
        assert!(remaining.contains(&"ccc".to_string()));
        assert!(remaining.contains(&"aaa".to_string()), "current is pinned");
        assert!(remaining.contains(&"bbb".to_string()), "previous is pinned");
    }

    #[test]
    fn normalize_lexical() {
        let p = Path::new("/a/b/c/../../d");
        assert_eq!(normalize(p), PathBuf::from("/a/d"));
    }
}
