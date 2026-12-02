//! Background bundle updater. 1:1 port of
//! `server/scripts/update-bundle.mjs`: lock-guarded single-flight, ETag
//! conditional release checks, SHA256SUMS integrity, zip-slip-guarded
//! extraction, Merkle verification, atomic publish + symlink flip, GC of
//! old bundles (keep 3, never current/previous), plus the Ed25519 manifest
//! signature verifier (wired for release manifests that carry signatures).

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use sha2::{Digest, Sha256};

use crate::platform::bundle_gate::{
    atomic_symlink, generate_bundle_manifest, verify_merkle, verify_wasm_magic,
    verify_manifest_signature,
};
use crate::platform::zip_extractor::extract_zip_safe;

pub const REPO_OWNER: &str = "meraxes89";
pub const REPO_NAME: &str = "streamify-apk";
pub const RELEASES_API: &str = "https://api.github.com/repos/meraxes89/streamify-apk/releases";
pub const LATEST_DOWNLOAD_BASE: &str =
    "https://github.com/meraxes89/streamify-apk/releases/latest/download";

static UPDATE_RUNNING: AtomicBool = AtomicBool::new(false);

/// SemVer parse + compare (1:1 with the Node helpers).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SemVer {
    pub major: u64,
    pub minor: u64,
    pub patch: u64,
    pub prerelease: String,
}

pub fn parse_semver(tag: &str) -> SemVer {
    if tag.is_empty() {
        return SemVer {
            major: 0,
            minor: 0,
            patch: 0,
            prerelease: String::new(),
        };
    }
    let clean = tag.trim().trim_start_matches('v');
    let (v_part, pre) = match clean.split_once('-') {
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
        prerelease: pre,
    }
}

pub fn compare_semver(a: &str, b: &str) -> std::cmp::Ordering {
    let va = parse_semver(a);
    let vb = parse_semver(b);
    let ord = va
        .major
        .cmp(&vb.major)
        .then(va.minor.cmp(&vb.minor))
        .then(va.patch.cmp(&vb.patch));
    if ord != std::cmp::Ordering::Equal {
        return ord;
    }
    match (va.prerelease.is_empty(), vb.prerelease.is_empty()) {
        (true, true) => std::cmp::Ordering::Equal,
        (true, false) => std::cmp::Ordering::Greater,
        (false, true) => std::cmp::Ordering::Less,
        (false, false) => va.prerelease.cmp(&vb.prerelease),
    }
}

fn read_json_file(path: &Path) -> Option<serde_json::Value> {
    fs::read_to_string(path)
        .ok()
        .and_then(|raw| serde_json::from_str(&raw).ok())
}

fn write_json_file(path: &Path, value: &serde_json::Value) {
    if let Ok(raw) = serde_json::to_string_pretty(value) {
        let _ = fs::write(path, raw);
    }
}

fn iso_now() -> String {
    crate::platform::bundle_gate::iso_now_public()
}

/// Resolve a GitHub token from env or `~/.config/gh/hosts.yml`.
fn resolve_github_token() -> Option<String> {
    if let Ok(t) = std::env::var("GITHUB_TOKEN") {
        if !t.is_empty() {
            return Some(t);
        }
    }
    if let Ok(t) = std::env::var("GH_TOKEN") {
        if !t.is_empty() {
            return Some(t);
        }
    }
    let home = std::env::var("HOME").ok()?;
    let hosts_path = Path::new(&home).join(".config/gh/hosts.yml");
    let content = fs::read_to_string(hosts_path).ok()?;
    let re = regex::Regex::new(r"oauth_token:\s*([^\s\r\n]+)").ok()?;
    re.captures(&content)
        .and_then(|c| c.get(1))
        .map(|m| m.as_str().to_string())
}

/// Only real GitHub hosts receive a PAT. A substring match would leak the
/// token to any URL that merely mentions "github.com" in a query string.
fn is_github_host(url: &str) -> bool {
    reqwest::Url::parse(url)
        .ok()
        .and_then(|parsed| parsed.host_str().map(str::to_string))
        .is_some_and(|host| host == "api.github.com" || host == "github.com")
}

/// Signature assets live next to the selected release asset, not behind a
/// separate "/latest" path that can resolve to a different release.
fn signature_url_for(download_url: &str) -> Option<String> {
    let (base, _) = download_url.rsplit_once('/')?;
    if base.is_empty() {
        return None;
    }
    Some(format!("{}/manifest.sig", base))
}

async fn fetch_json(url: &str, etag: Option<&str>) -> Result<(u16, Option<String>, serde_json::Value), String> {
    let client = crate::platform::upstream_client();
    let mut req = client
        .get(url)
        .timeout(Duration::from_secs(30))
        .header("User-Agent", "Streamify-Bundle-Updater/3.0.0")
        .header("Accept", "application/octet-stream, application/json");
    if let Some(etag) = etag {
        req = req.header("If-None-Match", etag);
    }
    if let (Some(token), true) = (resolve_github_token(), is_github_host(url)) {
        req = req.header("Authorization", format!("Bearer {}", token));
    }
    let res = req.send().await.map_err(|e| e.to_string())?;
    let status = res.status().as_u16();
    let etag_out = res
        .headers()
        .get("etag")
        .and_then(|v| v.to_str().ok())
        .map(String::from);
    let body: serde_json::Value = if status == 304 {
        serde_json::Value::Null
    } else {
        res.json().await.unwrap_or(serde_json::Value::Null)
    };
    Ok((status, etag_out, body))
}

async fn fetch_bytes(url: &str) -> Result<Vec<u8>, String> {
    let client = crate::platform::upstream_client();
    let mut req = client
        .get(url)
        .timeout(Duration::from_secs(120))
        .header("User-Agent", "Streamify-Bundle-Updater/3.0.0")
        .header("Accept", "application/octet-stream");
    if let (Some(token), true) = (resolve_github_token(), is_github_host(url)) {
        req = req.header("Authorization", format!("Bearer {}", token));
    }
    let res = req.send().await.map_err(|e| e.to_string())?;
    if res.status().as_u16() != 200 {
        return Err(format!("HTTP error {} fetching {}", res.status().as_u16(), url));
    }
    let bytes = res.bytes().await.map_err(|e| e.to_string())?;
    Ok(bytes.to_vec())
}

/// SHA256SUMS line -> hash for the entry containing `web-wasm` + `.zip`.
pub fn parse_sums_for_web_wasm(sums_text: &str) -> Option<String> {
    for line in sums_text.split('\n') {
        if line.contains("web-wasm") && line.ends_with(".zip") {
            let hash = line.trim().split_whitespace().next().unwrap_or("");
            if !hash.is_empty() {
                return Some(hash.to_string());
            }
        }
    }
    None
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum UpdateStatus {
    Locked,
    UpToDate,
    Offline,
    SeededLocal(String),
    Updated(String),
}

impl UpdateStatus {
    pub fn status_str(&self) -> &'static str {
        match self {
            UpdateStatus::Locked => "locked",
            UpdateStatus::UpToDate => "up-to-date",
            UpdateStatus::Offline => "offline",
            UpdateStatus::SeededLocal(_) => "seeded-local",
            UpdateStatus::Updated(_) => "updated",
        }
    }

    pub fn hash(&self) -> Option<String> {
        match self {
            UpdateStatus::SeededLocal(h) | UpdateStatus::Updated(h) => Some(h.clone()),
            _ => None,
        }
    }
}

pub struct BundleUpdatePaths {
    pub state_dir: PathBuf,
    pub cache_dir: PathBuf,
    pub bundles_dir: PathBuf,
    pub public_link: PathBuf,
    pub manifest_file: PathBuf,
}

impl BundleUpdatePaths {
    pub fn new(server_dir: &Path) -> Self {
        Self {
            state_dir: server_dir.join(".state"),
            cache_dir: server_dir.join(".cache"),
            bundles_dir: server_dir.join("bundles"),
            public_link: server_dir.join("public"),
            manifest_file: server_dir.join(".state").join("manifest.json"),
        }
    }
}

/// Core background update worker (1:1 with `runBundleUpdate`).
pub async fn run_bundle_update(server_dir: &Path, force: bool, target_tag: Option<&str>) -> UpdateStatus {
    if UPDATE_RUNNING.swap(true, Ordering::SeqCst) {
        // Single-flight: another update is active.
        return UpdateStatus::Locked;
    }
    let result = run_bundle_update_inner(server_dir, force, target_tag).await;
    UPDATE_RUNNING.store(false, Ordering::SeqCst);
    result
}

async fn run_bundle_update_inner(server_dir: &Path, force: bool, target_tag: Option<&str>) -> UpdateStatus {
    let paths = BundleUpdatePaths::new(server_dir);
    let lock_file = paths.state_dir.join("update.lock");
    let _ = fs::create_dir_all(&paths.state_dir);
    let _ = fs::create_dir_all(&paths.cache_dir);
    let _ = fs::create_dir_all(&paths.bundles_dir);

    // Single-flight lock: O_EXCL create.
    let lock_held = match fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&lock_file)
    {
        Ok(mut f) => {
            let _ = f.write_all(format!("{}\n", std::process::id()).as_bytes());
            true
        }
        Err(err) if err.kind() == std::io::ErrorKind::AlreadyExists => false,
        Err(_) => true,
    };
    if !lock_held {
        return UpdateStatus::Locked;
    }
    let _release = LockGuard(lock_file.clone());

    let mut local_manifest: serde_json::Value =
        read_json_file(&paths.manifest_file).unwrap_or_else(|| {
            serde_json::json!({ "channel": "beta", "current": null, "previous": null, "etag": null })
        });

    let mut target_release_tag: Option<String> = target_tag.map(String::from);
    let mut expected_hash: Option<String> = None;
    let mut download_url: Option<String> = None;
    let mut release_etag: Option<String> = None;

    // Step 1: resolve release metadata. Zero-auth static CDN redirect first.
    if target_tag.is_none() {
        if let Ok(sums_bytes) = fetch_bytes(&format!("{}/SHA256SUMS", LATEST_DOWNLOAD_BASE)).await {
            if let Ok(text) = String::from_utf8(sums_bytes) {
                expected_hash = parse_sums_for_web_wasm(&text);
                if target_release_tag.is_none() {
                    target_release_tag = Some("latest".to_string());
                }
                download_url = Some(format!("{}/Streamify-main-web-wasm.zip", LATEST_DOWNLOAD_BASE));
            }
        }
    }

    // Secondary: Releases API with ETag + SemVer sorting.
    if download_url.is_none() {
        let etag_opt = local_manifest.get("etag").and_then(|e| e.as_str());
        let conditional = if force { None } else { etag_opt };
        match fetch_json(RELEASES_API, conditional.map(|s| s.to_string()).as_deref()).await {
            Ok((304, _, _)) => return UpdateStatus::UpToDate,
            Ok((200, etag, releases)) => {
                if let Some(list) = releases.as_array() {
                    if !list.is_empty() {
                        let non_draft: Vec<&serde_json::Value> = list
                            .iter()
                            .filter(|r| !r.get("draft").and_then(|d| d.as_bool()).unwrap_or(false))
                            .collect();
                        let mut sorted: Vec<&serde_json::Value> = non_draft.clone();
                        sorted.sort_by(|a, b| {
                            let ta = a.get("tag_name").and_then(|t| t.as_str()).unwrap_or("");
                            let tb = b.get("tag_name").and_then(|t| t.as_str()).unwrap_or("");
                            compare_semver(tb, ta)
                        });
                        let selected = match target_tag {
                            Some(tag) => list
                                .iter()
                                .find(|r| r.get("tag_name").and_then(|t| t.as_str()) == Some(tag)),
                            None => sorted
                                .first()
                                .copied()
                                .or_else(|| list.first()),
                        };
                        if let Some(release) = selected {
                            if let Some(tag) = release.get("tag_name").and_then(|t| t.as_str()) {
                                target_release_tag = Some(tag.to_string());
                            }
                            release_etag = etag;
                            let assets = release
                                .get("assets")
                                .and_then(|a| a.as_array())
                                .cloned()
                                .unwrap_or_default();
                            let wasm_asset = assets
                                .iter()
                                .find(|a| {
                                    let name = a.get("name").and_then(|n| n.as_str()).unwrap_or("");
                                    name.contains("web-wasm") && name.ends_with(".zip")
                                });
                            let checksums_asset = assets
                                .iter()
                                .find(|a| a.get("name").and_then(|n| n.as_str()) == Some("SHA256SUMS"));
                            if let Some(asset) = wasm_asset {
                                download_url = asset
                                    .get("browser_download_url")
                                    .and_then(|u| u.as_str())
                                    .map(String::from);
                                if let Some(checksums) = checksums_asset {
                                    if let Some(url) = checksums
                                        .get("browser_download_url")
                                        .and_then(|u| u.as_str())
                                    {
                                        if let Ok(sums) = fetch_bytes(url).await {
                                            if let Ok(text) = String::from_utf8(sums) {
                                                let asset_name = asset
                                                    .get("name")
                                                    .and_then(|n| n.as_str())
                                                    .unwrap_or("");
                                                for line in text.split('\n') {
                                                    if line.contains(asset_name) {
                                                        if let Some(hash) =
                                                            line.trim().split_whitespace().next()
                                                        {
                                                            expected_hash =
                                                                Some(hash.to_string());
                                                        }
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
            _ => {
                // Network probe failed: maintain offline operation.
            }
        }
    }

    // Tertiary: local composeApp build auto-seeding.
    if download_url.is_none() {
        let local_build_dir = server_dir
            .join("..")
            .join("composeApp/build/dist/wasmJs/productionExecutable");
        if local_build_dir.exists()
            && verify_wasm_magic(&local_build_dir)
            && verify_merkle(&local_build_dir, None)
        {
            if let Ok((root_hash, _)) = generate_bundle_manifest(&local_build_dir) {
                let target_dir = paths.bundles_dir.join(&root_hash);
                if !target_dir.exists() {
                    let _ = copy_dir(&local_build_dir, &target_dir);
                }
                let _ = atomic_symlink(&paths.public_link, &target_dir);
                local_manifest["current"] = serde_json::json!(root_hash);
                local_manifest["updatedAt"] = serde_json::json!(iso_now());
                write_json_file(&paths.manifest_file, &local_manifest);
                return UpdateStatus::SeededLocal(root_hash);
            }
        }
        return UpdateStatus::Offline;
    }

    let download_url = download_url.expect("checked above");

    // Already running this bundle? The ZIP hash is compared against the
    // recorded archive hash; `current` now holds the Merkle root of the files.
    if !force {
        if let Some(expected) = expected_hash.as_deref() {
            let recorded = local_manifest
                .get("archiveSha256")
                .and_then(|v| v.as_str())
                .or_else(|| local_manifest.get("current").and_then(|v| v.as_str()))
                .unwrap_or("");
            if recorded == expected {
                return UpdateStatus::UpToDate;
            }
        }
    }

    // Download the archive.
    let zip_bytes = match fetch_bytes(&download_url).await {
        Ok(b) => b,
        Err(err) => {
            eprintln!("[update-bundle] download failed: {}", err);
            return UpdateStatus::Offline;
        }
    };

    let actual_zip_hash = {
        let mut hasher = Sha256::new();
        hasher.update(&zip_bytes);
        hex::encode(hasher.finalize())
    };
    if let Some(expected) = &expected_hash {
        if &actual_zip_hash != expected {
            eprintln!(
                "[update-bundle] Integrity mismatch! Expected {}, got {}",
                expected, actual_zip_hash
            );
            return UpdateStatus::Offline;
        }
    }

    // Staging is keyed by the archive hash; the published bundle is keyed by
    // the Merkle root so the boot gate verifies the directory name itself.
    let stage_dir = paths.cache_dir.join(format!("stage-{}", actual_zip_hash));
    let _ = fs::remove_dir_all(&stage_dir);
    let _ = fs::create_dir_all(&stage_dir);

    // Extract to staging with the zip-slip guard.
    if let Err(err) = extract_zip_safe(&zip_bytes, &stage_dir) {
        eprintln!("[update-bundle] extraction failed: {}", err);
        let _ = fs::remove_dir_all(&stage_dir);
        return UpdateStatus::Offline;
    }

    // Verify WASM magic + Merkle before publishing.
    if !verify_wasm_magic(&stage_dir) {
        eprintln!("[update-bundle] Extracted bundle failed WASM magic verification! Aborting.");
        let _ = fs::remove_dir_all(&stage_dir);
        return UpdateStatus::Offline;
    }
    let (bundle_hash, _) = match generate_bundle_manifest(&stage_dir) {
        Ok(generated) => generated,
        Err(err) => {
            eprintln!("[update-bundle] manifest generation failed: {}", err);
            let _ = fs::remove_dir_all(&stage_dir);
            return UpdateStatus::Offline;
        }
    };
    if !verify_merkle(&stage_dir, Some(&bundle_hash)) {
        eprintln!("[update-bundle] Extracted bundle failed Merkle verification! Aborting.");
        let _ = fs::remove_dir_all(&stage_dir);
        return UpdateStatus::Offline;
    }

    // Require the Ed25519 signature from the selected release. The signed
    // payload is the archive hash: it is stable (the local manifest gets a
    // fresh generatedAt) and already checked against SHA256SUMS.
    let sig_url = match signature_url_for(&download_url) {
        Some(url) => url,
        None => {
            eprintln!("[update-bundle] cannot derive signature URL");
            let _ = fs::remove_dir_all(&stage_dir);
            return UpdateStatus::Offline;
        }
    };
    let sig = match fetch_bytes(&sig_url).await {
        Ok(bytes) => bytes,
        Err(err) => {
            eprintln!("[update-bundle] signature fetch failed: {}", err);
            let _ = fs::remove_dir_all(&stage_dir);
            return UpdateStatus::Offline;
        }
    };
    let sig_b64 = match String::from_utf8(sig) {
        Ok(text) => text,
        Err(err) => {
            eprintln!("[update-bundle] invalid signature encoding: {}", err);
            let _ = fs::remove_dir_all(&stage_dir);
            return UpdateStatus::Offline;
        }
    };
    let pem = match fs::read_to_string(server_dir.join("pubkey.pem")) {
        Ok(text) => text,
        Err(err) => {
            eprintln!("[update-bundle] cannot read pubkey.pem: {}", err);
            let _ = fs::remove_dir_all(&stage_dir);
            return UpdateStatus::Offline;
        }
    };
    if !verify_manifest_signature(actual_zip_hash.as_bytes(), sig_b64.trim(), &pem) {
        eprintln!("[update-bundle] Ed25519 signature verification failed; aborting publish.");
        let _ = fs::remove_dir_all(&stage_dir);
        return UpdateStatus::Offline;
    }

    // Publish without deleting the directory the live symlink points at.
    let target_dir = paths.bundles_dir.join(&bundle_hash);
    let backup_dir = paths
        .bundles_dir
        .join(format!(".backup-{}-{}", bundle_hash, std::process::id()));
    let mut had_backup = false;
    if target_dir.exists() {
        if let Err(err) = fs::rename(&target_dir, &backup_dir) {
            eprintln!("[update-bundle] cannot retire previous bundle: {}", err);
            return UpdateStatus::Offline;
        }
        had_backup = true;
    }
    if let Err(err) = fs::rename(&stage_dir, &target_dir) {
        eprintln!("[update-bundle] publish failed: {}", err);
        if had_backup {
            let _ = fs::rename(&backup_dir, &target_dir);
        }
        return UpdateStatus::Offline;
    }
    if let Err(err) = atomic_symlink(&paths.public_link, &target_dir) {
        eprintln!("[update-bundle] symlink flip failed: {}", err);
        let _ = fs::rename(&target_dir, &stage_dir);
        if had_backup {
            let _ = fs::rename(&backup_dir, &target_dir);
        }
        return UpdateStatus::Offline;
    }
    if had_backup {
        let _ = fs::remove_dir_all(&backup_dir);
    }

    // Update manifest state outside the served root.
    let previous = local_manifest.get("current").cloned();
    local_manifest["previous"] = previous.unwrap_or(serde_json::Value::Null);
    local_manifest["current"] = serde_json::json!(bundle_hash);
    local_manifest["archiveSha256"] = serde_json::json!(actual_zip_hash);
    local_manifest["etag"] = release_etag
        .map(|e| serde_json::json!(e))
        .unwrap_or(serde_json::Value::Null);
    local_manifest["updatedAt"] = serde_json::json!(iso_now());
    local_manifest["releaseTag"] = serde_json::json!(target_release_tag.unwrap_or_default());
    write_json_file(&paths.manifest_file, &local_manifest);

    // GC old bundles (keep 3).
    gc_bundles(&paths.bundles_dir, &paths.manifest_file, 3);

    UpdateStatus::Updated(bundle_hash)
}

struct LockGuard(PathBuf);

impl Drop for LockGuard {
    fn drop(&mut self) {
        let _ = fs::remove_file(&self.0);
    }
}

/// Retain the N most recent bundles; never delete current/previous.
pub fn gc_bundles(bundles_dir: &Path, manifest_file: &Path, keep_count: usize) {
    let manifest = read_json_file(manifest_file).unwrap_or(serde_json::json!({}));
    let current = manifest.get("current").and_then(|v| v.as_str()).unwrap_or("");
    let previous = manifest.get("previous").and_then(|v| v.as_str()).unwrap_or("");

    let Ok(entries) = fs::read_dir(bundles_dir) else {
        return;
    };
    let mut list: Vec<(PathBuf, String, std::time::SystemTime)> = Vec::new();
    for entry in entries.flatten() {
        let path = entry.path();
        if entry.file_type().map(|t| t.is_dir()).unwrap_or(false) {
            let name = entry.file_name().to_string_lossy().to_string();
            let mtime = entry
                .metadata()
                .and_then(|m| m.modified())
                .unwrap_or(std::time::SystemTime::UNIX_EPOCH);
            list.push((path, name, mtime));
        }
    }
    list.sort_by(|a, b| b.2.cmp(&a.2));

    for (path, name, _) in list.into_iter().skip(keep_count) {
        if name != current && name != previous {
            let _ = fs::remove_dir_all(&path);
        }
    }
}

fn copy_dir(src: &Path, dst: &Path) -> std::io::Result<()> {
    fs::create_dir_all(dst)?;
    for entry in fs::read_dir(src)? {
        let entry = entry?;
        if entry.file_type()?.is_dir() {
            copy_dir(&entry.path(), &dst.join(entry.file_name()))?;
        } else {
            let _ = fs::copy(entry.path(), dst.join(entry.file_name()));
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn github_token_requires_an_exact_host() {
        assert!(is_github_host("https://api.github.com/repos/x/y/releases"));
        assert!(is_github_host("https://github.com/meraxes89/streamify-apk/releases/latest/download/a.zip"));
        assert!(!is_github_host("https://evil.tld/x?via=github.com"));
        assert!(!is_github_host("https://api.github.com.evil.tld/x"));
    }

    #[test]
    fn signature_is_fetched_from_the_selected_release() {
        assert_eq!(
            signature_url_for("https://github.com/o/r/releases/download/v1/a.zip"),
            Some("https://github.com/o/r/releases/download/v1/manifest.sig".to_string())
        );
        assert_eq!(
            signature_url_for("https://github.com/o/r/releases/latest/download/a.zip"),
            Some("https://github.com/o/r/releases/latest/download/manifest.sig".to_string())
        );
    }

    #[test]
    fn published_directory_name_matches_merkle_root() {
        let dir = tempfile::tempdir().unwrap();
        let bundle = dir.path().join("bundle");
        fs::create_dir_all(&bundle).unwrap();
        fs::write(bundle.join("index.html"), b"html").unwrap();
        let (root_hash, _) = generate_bundle_manifest(&bundle).unwrap();
        // The boot gate verifies the directory name against this root.
        assert!(verify_merkle(&bundle, Some(&root_hash)));
        assert!(!verify_merkle(&bundle, Some("0123456789abcdef")));
    }

    #[test]
    fn semver_parsing() {
        let v = parse_semver("v1.2.3-beta.1");
        assert_eq!((v.major, v.minor, v.patch), (1, 2, 3));
        assert_eq!(v.prerelease, "beta.1");
        let v0 = parse_semver("");
        assert_eq!((v0.major, v0.minor, v0.patch), (0, 0, 0));
    }

    #[test]
    fn semver_compare() {
        assert_eq!(compare_semver("v1.2.3", "1.2.3"), std::cmp::Ordering::Equal);
        assert_eq!(compare_semver("v1.2.4", "v1.2.3"), std::cmp::Ordering::Greater);
        assert_eq!(compare_semver("v1.2.3", "v1.2.4"), std::cmp::Ordering::Less);
        // Non-prerelease outranks prerelease.
        assert_eq!(compare_semver("1.0.0", "1.0.0-rc1"), std::cmp::Ordering::Greater);
        assert_eq!(compare_semver("v2.0.0-rc1", "2.0.0"), std::cmp::Ordering::Less);
    }

    #[test]
    fn sums_parsing() {
        let sums = "abc123  Streamify-main-web-wasm.zip\ndef456  other-file.txt\n";
        assert_eq!(
            parse_sums_for_web_wasm(sums),
            Some("abc123".to_string())
        );
        assert_eq!(parse_sums_for_web_wasm("nothing here"), None);
    }

    #[test]
    fn gc_keeps_recent_and_active() {
        let dir = tempfile::tempdir().unwrap();
        let bundles = dir.path().join("bundles");
        fs::create_dir_all(&bundles).unwrap();
        // e is newest; a is oldest.
        for (name, age_secs) in [("a", 40), ("b", 30), ("c", 20), ("d", 10), ("e", 1)] {
            let p = bundles.join(name);
            fs::create_dir_all(&p).unwrap();
            set_dir_mtime(&p, age_secs);
        }
        let manifest = dir.path().join("manifest.json");
        write_json_file(
            &manifest,
            &serde_json::json!({ "current": "e", "previous": "d" }),
        );
        gc_bundles(&bundles, &manifest, 3);
        let remaining: Vec<String> = fs::read_dir(&bundles)
            .unwrap()
            .flatten()
            .map(|entry| entry.file_name().to_string_lossy().to_string())
            .collect();
        // keep 3 of 5 by recency (e, d, c); a and b are removed.
        assert_eq!(remaining.len(), 3, "{:?}", remaining);
        assert!(remaining.contains(&"e".to_string())); // current pinned
        assert!(remaining.contains(&"d".to_string())); // previous pinned
        assert!(!remaining.contains(&"a".to_string()));
    }

    fn set_dir_mtime(path: &std::path::Path, age_secs: i64) {
        use std::ffi::CString;
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap();
        let target = now.as_secs() as i64 - age_secs;
        let ts = libc::timespec {
            tv_sec: target,
            tv_nsec: 0,
        };
        let times = [ts, ts];
        let c = CString::new(path.to_string_lossy().as_bytes().to_vec()).unwrap();
        unsafe {
            libc::utimensat(libc::AT_FDCWD, c.as_ptr(), times.as_ptr(), 0);
        }
    }
}
