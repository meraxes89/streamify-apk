//! Port of `server/src/platform/bundle-gate.mjs` — content-addressed
//! WASM bundle integrity and the atomic symlink.

use std::fs;
use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};

const WASM_MAGIC: [u8; 8] = [0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00];

/// Verifies that all `.wasm` files inside a bundle directory begin with
/// the standard WebAssembly magic bytes `\0asm\1\0\0\0` (and that at
/// least one exists).
pub fn verify_wasm_magic(bundle_dir: &Path) -> bool {
    let Ok(entries) = fs::read_dir(bundle_dir) else {
        return false;
    };
    let mut wasm_found = false;
    for ent in entries.flatten() {
        let name = ent.file_name().to_string_lossy().to_string();
        if ent.file_type().map(|t| t.is_file()).unwrap_or(false) && name.ends_with(".wasm") {
            wasm_found = true;
            let file_path = ent.path();
            let Ok(mut file) = fs::File::open(&file_path) else {
                return false;
            };
            use std::io::Read;
            let mut buf = [0u8; 8];
            let mut read = 0;
            while read < 8 {
                match file.read(&mut buf[read..]) {
                    Ok(0) => break,
                    Ok(n) => read += n,
                    Err(_) => return false,
                }
            }
            if read < 8 || buf != WASM_MAGIC {
                return false;
            }
        }
    }
    wasm_found
}

/// Computes or verifies the Merkle hash tree of a bundle directory
/// against its `.bundle.json` manifest.
///
/// Root = SHA-256 over the concatenation of `"{relPath}:{sha256}"` for
/// every file, sorted by relative path.
pub fn verify_merkle(bundle_dir: &Path, expected_root_hash: Option<&str>) -> bool {
    let manifest_path = bundle_dir.join(".bundle.json");
    let Ok(raw) = fs::read_to_string(&manifest_path) else {
        return false;
    };
    let Ok(manifest) = serde_json::from_str::<serde_json::Value>(&raw) else {
        return false;
    };
    let Some(files) = manifest.get("files").and_then(|v| v.as_object()) else {
        return false;
    };
    let Some(root_hash) = manifest.get("rootHash").and_then(|v| v.as_str()) else {
        return false;
    };
    if !root_hash.chars().all(|c| c.is_ascii_hexdigit()) || root_hash.len() != 64 {
        return false;
    }
    if let Some(expected) = expected_root_hash {
        if !root_hash.eq_ignore_ascii_case(expected) {
            return false;
        }
    }

    let mut sorted_rel_paths: Vec<&String> = files.keys().collect();
    sorted_rel_paths.sort();

    let mut root_hasher = Sha256::new();
    for rel_path in sorted_rel_paths {
        let full_path = bundle_dir.join(rel_path);
        let Ok(file_buf) = fs::read(&full_path) else {
            return false;
        };
        let file_hash = hex_sha256(&file_buf);
        if !file_hash.eq_ignore_ascii_case(files.get(rel_path).and_then(|v| v.as_str()).unwrap_or(""))
        {
            return false;
        }
        root_hasher.update(format!("{rel_path}:{file_hash}"));
    }

    let calculated_root = hex::encode(root_hasher.finalize());
    calculated_root.eq_ignore_ascii_case(root_hash)
}

fn hex_sha256(data: &[u8]) -> String {
    hex::encode(Sha256::digest(data))
}

/// Creates `.bundle.json` inside a bundle directory with per-file
/// SHA-256 hashes and the overall Merkle root hash.
pub fn generate_bundle_manifest(bundle_dir: &Path) -> Result<(String, usize), String> {
    fn walk(current: &Path, out: &mut Vec<PathBuf>) {
        let Ok(entries) = fs::read_dir(current) else {
            return;
        };
        for ent in entries.flatten() {
            let full = ent.path();
            if ent.file_type().map(|t| t.is_dir()).unwrap_or(false) {
                walk(&full, out);
            } else if ent.file_type().map(|t| t.is_file()).unwrap_or(false)
                && ent.file_name() != ".bundle.json"
            {
                out.push(full);
            }
        }
    }

    let mut all_files: Vec<PathBuf> = Vec::new();
    walk(bundle_dir, &mut all_files);
    all_files.sort();

    let mut file_hashes = serde_json::Map::new();
    let mut root_hasher = Sha256::new();
    for f in &all_files {
        let rel = f
            .strip_prefix(bundle_dir)
            .map(|p| p.to_string_lossy().to_string())
            .unwrap_or_default();
        let buf = fs::read(f).map_err(|e| e.to_string())?;
        let hash = hex_sha256(&buf);
        file_hashes.insert(rel.clone(), serde_json::Value::String(hash.clone()));
        root_hasher.update(format!("{rel}:{hash}"));
    }

    let root_hash = hex::encode(root_hasher.finalize());
    let manifest = serde_json::json!({
        "rootHash": root_hash,
        "generatedAt": crate::util::iso8601_now(),
        "files": file_hashes,
    });
    fs::write(
        bundle_dir.join(".bundle.json"),
        serde_json::to_string_pretty(&manifest).unwrap_or_default(),
    )
    .map_err(|e| e.to_string())?;
    Ok((root_hash, all_files.len()))
}

/// Atomically flips a symlink using symlink → unique tmp path →
/// `rename(2)` (concurrent readers never see a broken path).
///
/// A non-symlink directory at `link_path` (legacy layout) is retired
/// safely first.
pub fn atomic_symlink(link_path: &Path, target_dir: &Path) -> Result<(), String> {
    let parent = link_path
        .parent()
        .map(Path::to_path_buf)
        .unwrap_or_else(|| PathBuf::from("."));
    let tmp_link = parent.join(format!(
        ".tmp-link-{}-{}",
        std::process::id(),
        crate::util::epoch_ms()
    ));

    // Compute a relative target so the symlink stays relocatable.
    let relative_target = pathdiff_relative(&parent, target_dir);

    let result = (|| -> Result<(), String> {
        #[cfg(unix)]
        {
            std::os::unix::fs::symlink(&relative_target, &tmp_link).map_err(|e| e.to_string())?;
        }
        #[cfg(windows)]
        {
            let abs_target = if relative_target.is_absolute() {
                relative_target.clone()
            } else {
                parent.join(&relative_target)
            };
            std::os::windows::fs::symlink_dir(&abs_target, &tmp_link)
                .map_err(|e| e.to_string())?;
        }
        #[cfg(not(any(unix, windows)))]
        {
            let _ = &relative_target;
            return Err("symlinks unsupported on this platform".to_string());
        }

        // If the destination exists and is a directory (not a symlink),
        // POSIX rename(2) fails with EISDIR — retire it first.
        let link_meta = fs::symlink_metadata(link_path);
        if let Ok(meta) = &link_meta {
            if !meta.file_type().is_symlink() {
                let backup_legacy =
                    parent.join(format!(".legacy-public-{}", crate::util::epoch_ms()));
                fs::rename(link_path, &backup_legacy).map_err(|e| e.to_string())?;
                let _ = fs::remove_dir_all(&backup_legacy);
            }
        }

        fs::rename(&tmp_link, link_path).map_err(|e| e.to_string())?;
        Ok(())
    })();

    if result.is_err() {
        let _ = fs::remove_file(&tmp_link);
    }
    result
}

/// Minimal `path.relative(from, to)` for two absolute paths.
fn pathdiff_relative(from: &Path, to: &Path) -> PathBuf {
    let from_parts: Vec<_> = from.components().collect();
    let to_parts: Vec<_> = to.components().collect();
    let mut common = 0;
    while common < from_parts.len()
        && common < to_parts.len()
        && from_parts[common] == to_parts[common]
    {
        common += 1;
    }
    let mut out = PathBuf::new();
    for _ in common..from_parts.len() {
        out.push("..");
    }
    for part in &to_parts[common..] {
        out.push(part);
    }
    if out.as_os_str().is_empty() {
        PathBuf::from(".")
    } else {
        out
    }
}

/// Offline-first bundle gate (port of `enforceBundleGate`):
///
/// 1. Checks `.state/manifest.json` (current, then previous).
/// 2. If present and valid (Merkle + WASM magic), flips the atomic
///    symlink to `public`.
/// 3. Falls back to directory probing, legacy `public/` seeding, and a
///    local composeApp build, in that order.
/// 4. With `allow_degraded`, serves a self-refreshing placeholder.
///
/// Returns the active bundle path.
pub fn enforce_bundle_gate(
    base_dir: &Path,
    allow_degraded: bool,
) -> Result<PathBuf, String> {
    let state_dir = base_dir.join(".state");
    let bundles_dir = base_dir.join("bundles");
    let public_path = base_dir.join("public");
    let manifest_path = state_dir.join("manifest.json");

    fs::create_dir_all(&state_dir).map_err(|e| e.to_string())?;
    fs::create_dir_all(&bundles_dir).map_err(|e| e.to_string())?;

    let mut manifest = serde_json::json!({ "channel": "beta", "current": null, "previous": null });
    if let Ok(raw) = fs::read_to_string(&manifest_path) {
        if let Ok(parsed) = serde_json::from_str::<serde_json::Value>(&raw) {
            manifest = parsed;
        }
    }

    let mut candidates: Vec<String> = Vec::new();
    for key in ["current", "previous"] {
        if let Some(sha) = manifest.get(key).and_then(|v| v.as_str()) {
            if !sha.is_empty() {
                candidates.push(sha.to_string());
            }
        }
    }

    // If the manifest didn't list any, inspect the bundles directory.
    if candidates.is_empty() {
        if let Ok(entries) = fs::read_dir(&bundles_dir) {
            for ent in entries.flatten() {
                if ent.file_type().map(|t| t.is_dir()).unwrap_or(false) {
                    candidates.push(ent.file_name().to_string_lossy().to_string());
                }
            }
        }
    }

    for sha in &candidates {
        let dir = bundles_dir.join(sha);
        if dir.exists() && verify_wasm_magic(&dir) && verify_merkle(&dir, Some(sha)) {
            atomic_symlink(&public_path, &dir)?;
            if manifest.get("current").and_then(|v| v.as_str()) != Some(sha.as_str()) {
                manifest["previous"] = manifest["current"].clone();
                manifest["current"] = serde_json::Value::String(sha.clone());
                manifest["updatedAt"] =
                    serde_json::Value::String(crate::util::iso8601_now());
                let _ = fs::write(
                    &manifest_path,
                    serde_json::to_string_pretty(&manifest).unwrap_or_default(),
                );
            }
            return Ok(dir);
        }
    }

    // Legacy / initial checkout: seed content-addressed bundles from an
    // existing real public/ directory.
    if let Ok(meta) = fs::symlink_metadata(&public_path) {
        if !meta.file_type().is_symlink() {
            if verify_wasm_magic(&public_path) && verify_merkle(&public_path, None) {
                let (root_hash, _) = generate_bundle_manifest(&public_path)?;
                let target_dir = bundles_dir.join(&root_hash);
                if !target_dir.exists() {
                    copy_dir_recursive(&public_path, &target_dir)?;
                }
                atomic_symlink(&public_path, &target_dir)?;
                manifest["current"] = serde_json::Value::String(root_hash.clone());
                manifest["updatedAt"] =
                    serde_json::Value::String(crate::util::iso8601_now());
                let _ = fs::write(
                    &manifest_path,
                    serde_json::to_string_pretty(&manifest).unwrap_or_default(),
                );
                return Ok(target_dir);
            }
        }
    }

    // Local Kotlin Compose wasmJs build auto-detection.
    let local_build_dir = base_dir
        .join("..")
        .join("composeApp")
        .join("build/dist/wasmJs/productionExecutable");
    if local_build_dir.exists()
        && verify_wasm_magic(&local_build_dir)
        && verify_merkle(&local_build_dir, None)
    {
        let (root_hash, _) = generate_bundle_manifest(&local_build_dir)?;
        let target_dir = bundles_dir.join(&root_hash);
        if !target_dir.exists() {
            copy_dir_recursive(&local_build_dir, &target_dir)?;
        }
        atomic_symlink(&public_path, &target_dir)?;
        manifest["current"] = serde_json::Value::String(root_hash.clone());
        manifest["updatedAt"] = serde_json::Value::String(crate::util::iso8601_now());
        let _ = fs::write(
            &manifest_path,
            serde_json::to_string_pretty(&manifest).unwrap_or_default(),
        );
        return Ok(target_dir);
    }

    if allow_degraded {
        let placeholder_dir = state_dir.join("placeholder");
        fs::create_dir_all(&placeholder_dir).map_err(|e| e.to_string())?;
        let placeholder_html = PLACEHOLDER_HTML;
        fs::write(placeholder_dir.join("index.html"), placeholder_html)
            .map_err(|e| e.to_string())?;
        atomic_symlink(&public_path, &placeholder_dir)?;
        return Ok(placeholder_dir);
    }

    Err(
        "[FATAL] No valid WASM bundle found. Verification failed (Merkle/WASM magic).\n\
         A valid WebAssembly client must be present in server/bundles/ before starting."
            .to_string(),
    )
}

const PLACEHOLDER_HTML: &str = r#"<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <title>Streamify — Initializing</title>
  <style>
    body { font-family: system-ui, -apple-system, sans-serif; background: #0e0e11; color: #efeff1; display: flex; align-items: center; justify-content: center; min-height: 100vh; margin: 0; }
    .card { background: #18181b; border: 1px solid #27272a; border-radius: 12px; padding: 32px; max-width: 480px; text-align: center; box-shadow: 0 8px 24px rgba(0,0,0,0.5); }
    h1 { font-size: 20px; font-weight: 600; margin: 0 0 12px; }
    p { font-size: 14px; color: #a1a1aa; line-height: 1.5; margin: 0 0 20px; }
    .badge { display: inline-block; background: #27272a; color: #10b981; font-size: 12px; padding: 4px 10px; border-radius: 9999px; margin-bottom: 16px; font-weight: 500; }
    .spinner { width: 24px; height: 24px; border: 2px solid #27272a; border-top-color: #6366f1; border-radius: 50%; animation: spin 0.8s linear infinite; margin: 0 auto 16px; }
    @keyframes spin { to { transform: rotate(360deg); } }
  </style>
  <script>
    setInterval(async () => {
      try {
        const res = await fetch('/');
        const text = await res.text();
        if (!text.includes('Streamify — Initializing')) {
          window.location.reload();
        }
      } catch {}
    }, 3000);
  </script>
</head>
<body>
  <div class="card">
    <div class="badge">API Relay Active</div>
    <div class="spinner"></div>
    <h1>Initializing Client Bundle</h1>
    <p>Streamify server is running. Downloading and verifying the WebAssembly client bundle in the background. This page will reload automatically once ready.</p>
  </div>
</body>
</html>"#;

fn copy_dir_recursive(src: &Path, dst: &Path) -> Result<(), String> {
    fs::create_dir_all(dst).map_err(|e| e.to_string())?;
    for ent in fs::read_dir(src).map_err(|e| e.to_string())?.flatten() {
        let from = ent.path();
        let to = dst.join(ent.file_name());
        if ent.file_type().map(|t| t.is_dir()).unwrap_or(false) {
            copy_dir_recursive(&from, &to)?;
        } else {
            fs::copy(&from, &to).map_err(|e| e.to_string())?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn write_wasm(path: &Path) {
        fs::write(path, [0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00, 0xAA, 0xBB]).unwrap();
    }

    fn make_bundle(dir: &Path) -> String {
        fs::create_dir_all(dir).unwrap();
        write_wasm(&dir.join("app.wasm"));
        fs::write(dir.join("index.html"), "<html></html>").unwrap();
        let (root, count) = generate_bundle_manifest(dir).unwrap();
        assert_eq!(count, 2);
        root
    }

    #[test]
    fn wasm_magic_verification() {
        let tmp = tempfile::tempdir().unwrap();
        assert!(!verify_wasm_magic(tmp.path())); // no wasm at all
        write_wasm(&tmp.path().join("a.wasm"));
        assert!(verify_wasm_magic(tmp.path()));
        // Bad magic:
        fs::write(tmp.path().join("b.wasm"), [0u8; 16]).unwrap();
        assert!(!verify_wasm_magic(tmp.path()));
    }

    #[test]
    fn merkle_manifest_round_trip() {
        let tmp = tempfile::tempdir().unwrap();
        let bundle = tmp.path().join("bundle");
        let root = make_bundle(&bundle);
        assert!(verify_merkle(&bundle, Some(&root)));
        // Wrong expected root:
        assert!(!verify_merkle(
            &bundle,
            Some("0000000000000000000000000000000000000000000000000000000000000000")
        ));
        // Tampered file:
        fs::write(bundle.join("index.html"), "<html>tampered</html>").unwrap();
        assert!(!verify_merkle(&bundle, Some(&root)));
    }

    #[test]
    fn merkle_root_is_order_insensitive_canonical() {
        // Same content in two directories → identical roots.
        let tmp = tempfile::tempdir().unwrap();
        let b1 = tmp.path().join("b1");
        let b2 = tmp.path().join("b2");
        let r1 = make_bundle(&b1);
        let r2 = make_bundle(&b2);
        assert_eq!(r1, r2);
    }

    #[cfg(unix)]
    #[test]
    fn atomic_symlink_flips_atomically() {
        let tmp = tempfile::tempdir().unwrap();
        let target = tmp.path().join("bundles").join("abc");
        fs::create_dir_all(&target).unwrap();
        fs::write(target.join("f.txt"), b"x").unwrap();
        let link = tmp.path().join("public");
        atomic_symlink(&link, &target).unwrap();
        assert!(link.is_dir()); // follows the symlink
        assert!(fs::symlink_metadata(&link).unwrap().file_type().is_symlink());
        assert_eq!(fs::read(link.join("f.txt")).unwrap(), b"x");

        // Flip to another target atomically.
        let target2 = tmp.path().join("bundles").join("def");
        fs::create_dir_all(&target2).unwrap();
        fs::write(target2.join("f.txt"), b"y").unwrap();
        atomic_symlink(&link, &target2).unwrap();
        assert_eq!(fs::read(link.join("f.txt")).unwrap(), b"y");

        // Legacy real-directory retirement:
        let legacy = tmp.path().join("legacy");
        fs::create_dir_all(&legacy).unwrap();
        fs::write(legacy.join("old.txt"), b"old").unwrap();
        atomic_symlink(&legacy, &target).unwrap();
        assert!(fs::symlink_metadata(&legacy).unwrap().file_type().is_symlink());
    }

    #[test]
    fn pathdiff_relative_basics() {
        let a = Path::new("/x/server-rs/public");
        let b = Path::new("/x/server-rs/bundles/abc");
        assert_eq!(pathdiff_relative(a, b), PathBuf::from("../bundles/abc"));
        assert_eq!(
            pathdiff_relative(Path::new("/a"), Path::new("/a")),
            PathBuf::from(".")
        );
    }

    #[test]
    fn enforce_gate_degrades_to_placeholder() {
        let tmp = tempfile::tempdir().unwrap();
        let base = tmp.path().join("server");
        fs::create_dir_all(&base).unwrap();
        let active = enforce_bundle_gate(&base, true).unwrap();
        assert!(active.ends_with("placeholder"), "{active:?}");
        assert!(base.join("public").join("index.html").exists());
        let html = fs::read_to_string(base.join("public").join("index.html")).unwrap();
        assert!(html.contains("Streamify — Initializing"));
        assert!(html.contains("API Relay Active"));
    }

    #[test]
    fn enforce_gate_fatal_without_degraded() {
        let tmp = tempfile::tempdir().unwrap();
        let base = tmp.path().join("server");
        fs::create_dir_all(&base).unwrap();
        let err = enforce_bundle_gate(&base, false).unwrap_err();
        assert!(err.contains("[FATAL]"));
        assert!(err.contains("Merkle"));
    }

    #[cfg(unix)]
    #[test]
    fn enforce_gate_accepts_valid_bundle() {
        let tmp = tempfile::tempdir().unwrap();
        let base = tmp.path().join("server");
        fs::create_dir_all(&base).unwrap();
        let bundle = base.join("bundles").join("will-be-replaced");
        let root = make_bundle(&bundle);
        // Rename the directory to its content hash (content-addressed).
        let final_dir = base.join("bundles").join(&root);
        fs::rename(&bundle, &final_dir).unwrap();

        let active = enforce_bundle_gate(&base, false).unwrap();
        assert_eq!(active, final_dir);
        // The manifest records the current bundle.
        let manifest: serde_json::Value =
            serde_json::from_str(&fs::read_to_string(base.join(".state/manifest.json")).unwrap())
                .unwrap();
        assert_eq!(manifest["current"].as_str().unwrap(), root);
    }

    #[cfg(unix)]
    #[test]
    fn enforce_gate_seeds_from_legacy_public() {
        let tmp = tempfile::tempdir().unwrap();
        let base = tmp.path().join("server");
        let public = base.join("public");
        make_bundle(&public); // legacy real directory
        let active = enforce_bundle_gate(&base, false).unwrap();
        assert!(active.starts_with(base.join("bundles")));
        assert!(fs::symlink_metadata(&public).unwrap().file_type().is_symlink());
        assert!(verify_merkle(&active, None));
    }
}
