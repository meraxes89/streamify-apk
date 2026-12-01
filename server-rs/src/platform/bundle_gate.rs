//! Content-addressed WASM bundle gate. 1:1 port of
//! `server/src/platform/bundle-gate.mjs`: WASM magic verification, Merkle
//! tree over per-file SHA-256 hashes, atomic symlink flips, offline-first
//! gate with placeholder fallback, and Ed25519 manifest signature
//! verification (pubkey.pem).

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};

pub const WASM_MAGIC: [u8; 8] = [0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00];

/// Verify that all `.wasm` files in a bundle directory begin with
/// `\0asm\1\0\0\0` and at least one wasm exists.
pub fn verify_wasm_magic(bundle_dir: &Path) -> bool {
    let Ok(entries) = fs::read_dir(bundle_dir) else {
        return false;
    };
    let mut wasm_found = false;
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().to_string();
        if entry.file_type().map(|t| t.is_file()).unwrap_or(false) && name.ends_with(".wasm") {
            wasm_found = true;
            let Ok(mut f) = fs::File::open(entry.path()) else {
                return false;
            };
            let mut buf = [0u8; 8];
            use std::io::Read;
            let bytes_read = f.read(&mut buf).unwrap_or(0);
            if bytes_read < 8 || buf != WASM_MAGIC {
                return false;
            }
        }
    }
    wasm_found
}

fn is_hex_sha(s: &str) -> bool {
    s.len() == 64 && s.bytes().all(|b| b.is_ascii_hexdigit())
}

fn walk_files(dir: &Path, out: &mut Vec<PathBuf>) {
    let Ok(entries) = fs::read_dir(dir) else {
        return;
    };
    let mut dirs: Vec<PathBuf> = Vec::new();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().to_string();
        let path = entry.path();
        if entry.file_type().map(|t| t.is_dir()).unwrap_or(false) {
            dirs.push(path);
        } else if name != ".bundle.json" {
            out.push(path);
        }
    }
    dirs.sort();
    for d in dirs {
        walk_files(&d, out);
    }
}

fn file_sha256(path: &Path) -> Option<String> {
    let mut hasher = Sha256::new();
    let data = fs::read(path).ok()?;
    hasher.update(&data);
    Some(hex::encode(hasher.finalize()))
}

/// Compute or verify the Merkle hash tree of a bundle directory against
/// its `.bundle.json` manifest (root = sha256 of `relPath:fileHash` lines
/// sorted by relPath).
pub fn verify_merkle(bundle_dir: &Path, expected_root_hash: Option<&str>) -> bool {
    let manifest_path = bundle_dir.join(".bundle.json");
    let Ok(raw) = fs::read_to_string(&manifest_path) else {
        return false;
    };
    let Ok(manifest) = serde_json::from_str::<serde_json::Value>(&raw) else {
        return false;
    };
    let Some(files) = manifest.get("files").and_then(|f| f.as_object()) else {
        return false;
    };
    let Some(root_hash) = manifest.get("rootHash").and_then(|r| r.as_str()) else {
        return false;
    };
    if !is_hex_sha(root_hash) {
        return false;
    }
    if let Some(expected) = expected_root_hash {
        if root_hash.to_lowercase() != expected.to_lowercase() {
            return false;
        }
    }

    let mut root_hasher = Sha256::new();
    let mut rel_paths: Vec<&String> = files.keys().collect();
    rel_paths.sort();

    for rel_path in rel_paths {
        let expected_hash = files.get(rel_path.as_str()).and_then(|h| h.as_str()).unwrap_or("");
        let full_path = bundle_dir.join(rel_path);
        let Some(file_hash) = file_sha256(&full_path) else {
            return false;
        };
        if file_hash != expected_hash.to_lowercase() {
            return false;
        }
        root_hasher.update(format!("{}:{}", rel_path, file_hash).as_bytes());
    }

    let calculated_root = hex::encode(root_hasher.finalize());
    calculated_root == root_hash.to_lowercase()
}

/// Create `.bundle.json` with per-file SHA-256 hashes and the Merkle root.
pub fn generate_bundle_manifest(bundle_dir: &Path) -> std::io::Result<(String, usize)> {
    let mut all_files: Vec<PathBuf> = Vec::new();
    walk_files(bundle_dir, &mut all_files);
    all_files.sort();

    let mut file_hashes: Vec<(String, String)> = Vec::new();
    let mut root_hasher = Sha256::new();
    for f in &all_files {
        let rel = f
            .strip_prefix(bundle_dir)
            .unwrap_or(f)
            .to_string_lossy()
            .replace('\\', "/");
        let hash = file_sha256(f).unwrap_or_default();
        root_hasher.update(format!("{}:{}", rel, hash).as_bytes());
        file_hashes.push((rel, hash));
    }

    let root_hash = hex::encode(root_hasher.finalize());
    let mut files_obj = serde_json::Map::new();
    for (rel, hash) in &file_hashes {
        files_obj.insert(rel.clone(), serde_json::json!(hash));
    }
    let manifest = serde_json::json!({
        "rootHash": root_hash,
        "generatedAt": chrono_like_iso_now(),
        "files": serde_json::Value::Object(files_obj),
    });
    let mut out = fs::File::create(bundle_dir.join(".bundle.json"))?;
    out.write_all(serde_json::to_string_pretty(&manifest).unwrap_or_default().as_bytes())?;
    Ok((root_hash, all_files.len()))
}

fn chrono_like_iso_now() -> String {
    let now = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0);
    // Days->date conversion (UTC), enough for manifest metadata.
    let days = now.div_euclid(86400);
    let secs_of_day = now.rem_euclid(86400);
    let (y, m, d) = civil_from_days(days);
    format!(
        "{:04}-{:02}-{:02}T{:02}:{:02}:{:02}.000Z",
        y,
        m,
        d,
        secs_of_day / 3600,
        (secs_of_day % 3600) / 60,
        secs_of_day % 60
    )
}

/// ISO-8601 UTC timestamp for manifest metadata (shared with the updater).
pub fn iso_now_public() -> String {
    chrono_like_iso_now()
}

/// Howard Hinnant's civil_from_days algorithm.
fn civil_from_days(z: i64) -> (i64, u32, u32) {
    let z = z + 719468;
    let era = z.div_euclid(146097);
    let doe = z.rem_euclid(146097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if m <= 2 { y + 1 } else { y }, m, d)
}

/// Atomically flip a symlink: symlink to a unique tmp path then rename(2).
/// Retires a non-symlink destination safely first.
pub fn atomic_symlink(link_path: &Path, target_dir: &Path) -> std::io::Result<()> {
    let parent = link_path.parent().unwrap_or_else(|| Path::new("."));
    let tmp_link = parent.join(format!(
        ".tmp-link-{}-{}",
        std::process::id(),
        crate::stream::cache_entry::now_millis()
    ));

    // Relative target so the symlink remains relocatable. Both the link
    // and the target live under the same server directory in every call
    // site (`public` and `bundles/<sha>` / `.state/placeholder`).
    let relative_target = target_dir
        .strip_prefix(parent)
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|_| target_dir.to_path_buf());

    #[cfg(unix)]
    {
        if let Err(err) = std::os::unix::fs::symlink(&relative_target, &tmp_link) {
            return Err(err);
        }
    }
    #[cfg(not(unix))]
    {
        let _ = relative_target;
        return Err(std::io::Error::new(
            std::io::ErrorKind::Unsupported,
            "symlinks unsupported on this platform",
        ));
    }

    // If the destination exists and is a real directory (legacy layout),
    // rename(2) fails with EISDIR; retire it first.
    let metadata = fs::symlink_metadata(link_path);
    match metadata {
        Ok(meta) => {
            let is_symlink = meta.file_type().is_symlink();
            if !is_symlink {
                let backup_legacy = parent.join(format!(
                    ".legacy-public-{}",
                    crate::stream::cache_entry::now_millis()
                ));
                let _ = fs::rename(link_path, &backup_legacy);
                let _ = fs::remove_dir_all(&backup_legacy);
            }
        }
        Err(_) => {}
    }

    if let Err(err) = fs::rename(&tmp_link, link_path) {
        let _ = fs::remove_file(&tmp_link);
        return Err(err);
    }
    Ok(())
}

/// Path helpers.

/// Verify an Ed25519 signature over the manifest data using the pinned
/// `pubkey.pem` (raw 32-byte or SPKI-wrapped Ed25519 public key).
pub fn verify_manifest_signature(
    manifest_data: &[u8],
    signature_base64: &str,
    pubkey_pem: &str,
) -> bool {
    use base64::engine::general_purpose::STANDARD;
    use base64::Engine as _;
    use ed25519_dalek::{Signature, Verifier, VerifyingKey};

    let Ok(sig_bytes) = STANDARD.decode(signature_base64) else {
        return false;
    };
    let Ok(key_bytes) = extract_ed25519_public_key(pubkey_pem) else {
        return false;
    };
    let Ok(key_arr) = <[u8; 32]>::try_from(key_bytes.as_slice()) else {
        return false;
    };
    let Ok(verifying) = VerifyingKey::from_bytes(&key_arr) else {
        return false;
    };
    let Ok(sig_arr) = <[u8; 64]>::try_from(sig_bytes.as_slice()) else {
        return false;
    };
    let sig = Signature::from_bytes(&sig_arr);
    verifying.verify(manifest_data, &sig).is_ok()
}

/// Parse a PEM `PUBLIC KEY` block into the raw 32-byte Ed25519 key
/// (supports SPKI-wrapped 44-byte DER and raw 32-byte payloads).
pub fn extract_ed25519_public_key(pem: &str) -> Result<Vec<u8>, String> {
    let begin = pem
        .find("-----BEGIN PUBLIC KEY-----")
        .ok_or("missing BEGIN marker")?;
    let end = pem
        .find("-----END PUBLIC KEY-----")
        .ok_or("missing END marker")?;
    let b64: String = pem[begin + "-----BEGIN PUBLIC KEY-----".len()..end]
        .chars()
        .filter(|c| !c.is_whitespace())
        .collect();

    use base64::engine::general_purpose::STANDARD;
    use base64::Engine as _;
    let der = STANDARD
        .decode(&b64)
        .map_err(|e| format!("invalid base64: {}", e))?;

    if der.len() == 44 {
        // SPKI: 12-byte header + 32-byte key.
        Ok(der[12..].to_vec())
    } else if der.len() == 32 {
        Ok(der)
    } else {
        Err(format!("unexpected Ed25519 public key length: {}", der.len()))
    }
}

/// Offline-first bundle gate:
/// 1. `.state/manifest.json` candidates (current, then previous).
/// 2. Verified (Merkle + WASM magic) -> atomic symlink flip to `public`.
/// 3. Legacy `public/` directory seeding; local composeApp build seeding.
/// 4. `allow_degraded` -> placeholder UI directory.
pub fn enforce_bundle_gate(base_dir: &Path, allow_degraded: bool) -> std::io::Result<PathBuf> {
    let state_dir = base_dir.join(".state");
    let bundles_dir = base_dir.join("bundles");
    let public_path = base_dir.join("public");
    let manifest_path = state_dir.join("manifest.json");

    fs::create_dir_all(&state_dir)?;
    fs::create_dir_all(&bundles_dir)?;

    let mut manifest: serde_json::Value = if manifest_path.exists() {
        fs::read_to_string(&manifest_path)
            .ok()
            .and_then(|raw| serde_json::from_str(&raw).ok())
            .unwrap_or_else(|| serde_json::json!({ "channel": "beta", "current": null, "previous": null }))
    } else {
        serde_json::json!({ "channel": "beta", "current": null, "previous": null })
    };

    let mut candidates: Vec<String> = Vec::new();
    for key in ["current", "previous"] {
        if let Some(sha) = manifest.get(key).and_then(|v| v.as_str()) {
            if !sha.is_empty() {
                candidates.push(sha.to_string());
            }
        }
    }

    if candidates.is_empty() && bundles_dir.exists() {
        let mut dirs: Vec<String> = fs::read_dir(&bundles_dir)
            .map(|entries| {
                entries
                    .flatten()
                    .filter(|e| e.file_type().map(|t| t.is_dir()).unwrap_or(false))
                    .map(|e| e.file_name().to_string_lossy().to_string())
                    .collect()
            })
            .unwrap_or_default();
        dirs.sort();
        candidates.extend(dirs);
    }

    for sha in &candidates {
        let dir = bundles_dir.join(sha);
        if dir.exists()
            && verify_wasm_magic(&dir)
            && verify_merkle(&dir, Some(sha))
        {
            atomic_symlink(&public_path, &dir)?;
            if manifest.get("current").and_then(|v| v.as_str()) != Some(sha.as_str()) {
                let previous = manifest.get("current").cloned();
                manifest["previous"] = previous.unwrap_or(serde_json::Value::Null);
                manifest["current"] = serde_json::json!(sha);
                manifest["updatedAt"] = serde_json::json!(chrono_like_iso_now());
                let _ = write_json(&manifest_path, &manifest);
            }
            return Ok(dir);
        }
    }

    // Legacy `public/` real directory.
    if public_path.exists()
        && fs::symlink_metadata(&public_path)
            .map(|m| !m.file_type().is_symlink())
            .unwrap_or(false)
        && verify_wasm_magic(&public_path)
    {
        if let Ok((root_hash, _)) = generate_bundle_manifest(&public_path) {
            let target_dir = bundles_dir.join(&root_hash);
            if !target_dir.exists() {
                copy_dir_recursive(&public_path, &target_dir)?;
            }
            atomic_symlink(&public_path, &target_dir)?;
            manifest["current"] = serde_json::json!(root_hash);
            manifest["updatedAt"] = serde_json::json!(chrono_like_iso_now());
            let _ = write_json(&manifest_path, &manifest);
            return Ok(target_dir);
        }
    }

    // Local Kotlin Compose wasmJs build.
    let local_build_dir = base_dir
        .join("..")
        .join("composeApp/build/dist/wasmJs/productionExecutable");
    if local_build_dir.exists() && verify_wasm_magic(&local_build_dir) {
        if let Ok((root_hash, _)) = generate_bundle_manifest(&local_build_dir) {
            let target_dir = bundles_dir.join(&root_hash);
            if !target_dir.exists() {
                copy_dir_recursive(&local_build_dir, &target_dir)?;
            }
            atomic_symlink(&public_path, &target_dir)?;
            manifest["current"] = serde_json::json!(root_hash);
            manifest["updatedAt"] = serde_json::json!(chrono_like_iso_now());
            let _ = write_json(&manifest_path, &manifest);
            return Ok(target_dir);
        }
    }

    if allow_degraded {
        let placeholder_dir = state_dir.join("placeholder");
        fs::create_dir_all(&placeholder_dir)?;
        let placeholder_html = r#"<!DOCTYPE html>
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
        fs::write(placeholder_dir.join("index.html"), placeholder_html)?;
        atomic_symlink(&public_path, &placeholder_dir)?;
        return Ok(placeholder_dir);
    }

    Err(std::io::Error::other(
        "[FATAL] No valid WASM bundle found. Verification failed (Merkle/WASM magic). \
         A valid WebAssembly client must be present in bundles/ before starting.",
    ))
}

fn write_json(path: &Path, value: &serde_json::Value) -> std::io::Result<()> {
    fs::write(path, serde_json::to_string_pretty(value).unwrap_or_default())
}

fn copy_dir_recursive(src: &Path, dst: &Path) -> std::io::Result<()> {
    fs::create_dir_all(dst)?;
    for entry in fs::read_dir(src)? {
        let entry = entry?;
        let file_type = entry.file_type()?;
        let target = dst.join(entry.file_name());
        if file_type.is_dir() {
            copy_dir_recursive(&entry.path(), &target)?;
        } else {
            let _ = fs::copy(entry.path(), target);
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn write_wasm(path: &Path, magic: bool) {
        let mut bytes = Vec::new();
        if magic {
            bytes.extend_from_slice(&WASM_MAGIC);
        } else {
            bytes.extend_from_slice(b"NOTWASM!");
        }
        bytes.extend_from_slice(b"payload");
        fs::write(path, bytes).unwrap();
    }

    #[test]
    fn verifies_wasm_magic() {
        let dir = tempfile::tempdir().unwrap();
        write_wasm(&dir.path().join("app.wasm"), true);
        assert!(verify_wasm_magic(dir.path()));

        let dir2 = tempfile::tempdir().unwrap();
        write_wasm(&dir2.path().join("app.wasm"), false);
        assert!(!verify_wasm_magic(dir2.path()));

        let dir3 = tempfile::tempdir().unwrap();
        assert!(!verify_wasm_magic(dir3.path())); // no wasm at all
    }

    #[test]
    fn merkle_roundtrip_and_tamper() {
        let dir = tempfile::tempdir().unwrap();
        fs::write(dir.path().join("index.html"), b"<html></html>").unwrap();
        write_wasm(&dir.path().join("app.wasm"), true);
        let (root_hash, count) = generate_bundle_manifest(dir.path()).unwrap();
        assert_eq!(count, 2);
        assert!(verify_merkle(dir.path(), Some(&root_hash)));
        assert!(verify_merkle(dir.path(), None));

        // Wrong expected root.
        assert!(!verify_merkle(dir.path(), Some(&"0".repeat(64))));

        // Tamper with a file.
        fs::write(dir.path().join("index.html"), b"<html>tampered</html>").unwrap();
        assert!(!verify_merkle(dir.path(), None));
    }

    #[test]
    fn atomic_symlink_flips_and_retires_directory() {
        let base = tempfile::tempdir().unwrap();
        let bundle = base.path().join("bundle-a");
        fs::create_dir_all(&bundle).unwrap();
        fs::write(bundle.join("index.html"), b"x").unwrap();
        let link = base.path().join("public");
        atomic_symlink(&link, &bundle).unwrap();
        assert!(link.is_symlink());
        assert!(link.join("index.html").exists());

        // Flip to a second bundle atomically.
        let bundle_b = base.path().join("bundle-b");
        fs::create_dir_all(&bundle_b).unwrap();
        fs::write(bundle_b.join("index.html"), b"y").unwrap();
        atomic_symlink(&link, &bundle_b).unwrap();
        assert!(link.join("index.html").exists());
        assert_eq!(fs::read_to_string(link.join("index.html")).unwrap(), "y");
    }

    #[test]
    fn ed25519_signature_verification() {
        use ed25519_dalek::{Signature, Signer, SigningKey};
        use base64::engine::general_purpose::STANDARD;
        use base64::Engine as _;

        let mut seed = [0u8; 32];
        for (i, b) in seed.iter_mut().enumerate() {
            *b = i as u8;
        }
        let signing = SigningKey::from_bytes(&seed);
        let verifying = signing.verifying_key();

        // SPKI PEM (Node-compatible).
        let spki_der = [
            0x30, 0x2a, 0x30, 0x05, 0x06, 0x03, 0x2b, 0x65, 0x70, 0x03, 0x21, 0x00,
        ]
        .iter()
        .chain(verifying.as_bytes().iter())
        .copied()
        .collect::<Vec<u8>>();
        let pem = format!(
            "-----BEGIN PUBLIC KEY-----\n{}\n-----END PUBLIC KEY-----\n",
            STANDARD.encode(&spki_der)
        );

        let data = b"manifest-payload";
        let sig: Signature = signing.sign(data);
        let sig_b64 = STANDARD.encode(sig.to_bytes());

        assert!(verify_manifest_signature(data, &sig_b64, &pem));

        // Tampered payload -> false.
        assert!(!verify_manifest_signature(b"manifest-payload!", &sig_b64, &pem));

        // Corrupted signature -> false.
        let mut bad = sig.to_bytes().clone();
        bad[0] ^= 0xFF;
        let bad_b64 = STANDARD.encode(bad);
        assert!(!verify_manifest_signature(data, &bad_b64, &pem));

        // Garbage PEM -> false.
        assert!(!verify_manifest_signature(data, &sig_b64, "not a pem"));
    }

    #[test]
    fn bundle_gate_enforcement() {
        let base = tempfile::tempdir().unwrap();
        // Degraded mode creates the placeholder.
        let active = enforce_bundle_gate(base.path(), true).unwrap();
        assert!(active.join("index.html").exists());
        assert!(base.path().join("public").is_symlink());

        // No bundle + no degrade -> fatal error.
        let base2 = tempfile::tempdir().unwrap();
        assert!(enforce_bundle_gate(base2.path(), false).is_err());
    }
}
