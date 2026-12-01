//! Port of `server/src/platform/zip-extractor.mjs` — the safe ZIP
//! extractor (EOCD scan, zip-slip guard, 100 MiB entry cap, stored +
//! deflate methods).

use std::io::Read;
use std::path::{Path, PathBuf};

/// Maximum uncompressed entry size (zip-bomb mitigation).
const MAX_ENTRY_SIZE: u64 = 100 * 1024 * 1024;

/// Parse a ZIP archive buffer and extract files safely to `dest_dir`.
///
/// * Enforces zip-slip prevention: no entry escapes `dest_dir`.
/// * Enforces a max uncompressed entry size.
/// * Stored (0) and Deflated (8) entries only.
pub fn extract_zip_safe(zip_buffer: &[u8], dest_dir: &Path) -> Result<(), String> {
    let resolved_dest = dest_dir.to_path_buf();
    if !resolved_dest.exists() {
        std::fs::create_dir_all(&resolved_dest).map_err(|e| e.to_string())?;
    }

    // Find the End of Central Directory (EOCD) record (0x06054b50).
    let mut eocd_offset: Option<usize> = None;
    let scan_start = zip_buffer.len().saturating_sub(65_558);
    let mut i = zip_buffer.len().saturating_sub(22);
    while i >= scan_start {
        if read_u32le(zip_buffer, i) == Some(0x06054b50) {
            eocd_offset = Some(i);
            break;
        }
        i = match i.checked_sub(1) {
            Some(v) => v,
            None => break,
        };
    }
    let eocd_offset = eocd_offset
        .ok_or_else(|| "[extractZipSafe] Invalid ZIP archive: EOCD not found".to_string())?;

    let cd_total_entries = read_u16le(zip_buffer, eocd_offset + 10)
        .ok_or_else(|| "[extractZipSafe] Truncated EOCD".to_string())?;
    let cd_offset = read_u32le(zip_buffer, eocd_offset + 16)
        .ok_or_else(|| "[extractZipSafe] Truncated EOCD".to_string())? as usize;

    let mut current_cd_offset = cd_offset;
    for _ in 0..cd_total_entries {
        if read_u32le(zip_buffer, current_cd_offset) != Some(0x02014b50) {
            return Err(format!(
                "[extractZipSafe] Corrupt Central Directory entry at offset {current_cd_offset}"
            ));
        }

        let compression_method =
            read_u16le(zip_buffer, current_cd_offset + 10).unwrap_or(9999);
        let compressed_size = read_u32le(zip_buffer, current_cd_offset + 20).unwrap_or(0) as usize;
        let uncompressed_size = read_u32le(zip_buffer, current_cd_offset + 24).unwrap_or(0) as u64;
        let file_name_length = read_u16le(zip_buffer, current_cd_offset + 28).unwrap_or(0) as usize;
        let extra_field_length =
            read_u16le(zip_buffer, current_cd_offset + 30).unwrap_or(0) as usize;
        let file_comment_length =
            read_u16le(zip_buffer, current_cd_offset + 32).unwrap_or(0) as usize;
        let local_header_offset = read_u32le(zip_buffer, current_cd_offset + 42).unwrap_or(0) as usize;

        let name_start = current_cd_offset + 46;
        let name_end = name_start + file_name_length;
        if name_end > zip_buffer.len() {
            return Err("[extractZipSafe] Corrupt entry name".to_string());
        }
        let file_name = String::from_utf8_lossy(&zip_buffer[name_start..name_end]).to_string();

        // ZIP-SLIP GUARD.
        let target_path = safe_join(&resolved_dest, &file_name)?;

        if uncompressed_size > MAX_ENTRY_SIZE {
            return Err(format!(
                "[extractZipSafe] Oversized ZIP entry blocked: {file_name} ({uncompressed_size} bytes)"
            ));
        }

        // Advance to the next Central Directory entry.
        current_cd_offset += 46 + file_name_length + extra_field_length + file_comment_length;

        // Directory entry?
        if file_name.ends_with('/') || file_name.ends_with('\\') {
            std::fs::create_dir_all(&target_path).map_err(|e| e.to_string())?;
            continue;
        }

        // Read the local file header to find the data start.
        if read_u32le(zip_buffer, local_header_offset) != Some(0x04034b50) {
            return Err(format!(
                "[extractZipSafe] Corrupt local file header for {file_name}"
            ));
        }
        let local_file_name_length =
            read_u16le(zip_buffer, local_header_offset + 26).unwrap_or(0) as usize;
        let local_extra_length =
            read_u16le(zip_buffer, local_header_offset + 28).unwrap_or(0) as usize;
        let data_start = local_header_offset + 30 + local_file_name_length + local_extra_length;
        let data_end = data_start + compressed_size;
        if data_end > zip_buffer.len() {
            return Err("[extractZipSafe] Truncated entry data".to_string());
        }
        let raw_data = &zip_buffer[data_start..data_end];

        let file_data: Vec<u8> = match compression_method {
            0 => raw_data.to_vec(),
            8 => {
                let mut inflater = flate2::read::DeflateDecoder::new(raw_data);
                let mut out = Vec::with_capacity(uncompressed_size as usize);
                inflater
                    .read_to_end(&mut out)
                    .map_err(|e| format!("[extractZipSafe] inflate {file_name}: {e}"))?;
                out
            }
            other => {
                return Err(format!(
                    "[extractZipSafe] Unsupported compression method {other} for {file_name}"
                ));
            }
        };
        if file_data.len() as u64 > MAX_ENTRY_SIZE {
            return Err(format!(
                "[extractZipSafe] Oversized ZIP entry blocked: {file_name} ({} bytes)",
                file_data.len()
            ));
        }

        if let Some(parent) = target_path.parent() {
            std::fs::create_dir_all(parent).map_err(|e| e.to_string())?;
        }
        std::fs::write(&target_path, &file_data).map_err(|e| e.to_string())?;
    }

    Ok(())
}

/// Resolve `name` under `dest`, rejecting traversal outside `dest`
/// (the equivalent of Node's `path.resolve` + prefix check).
fn safe_join(dest: &Path, name: &str) -> Result<PathBuf, String> {
    let mut out = dest.to_path_buf();
    for seg in name.split(['/', '\\']) {
        match seg {
            "" | "." => {}
            ".." => {
                return Err(format!(
                    "[extractZipSafe] Zip-slip attempt detected and blocked: {name}"
                ));
            }
            s => {
                // Reject platform-illegal components conservatively.
                if s.contains('\0') {
                    return Err(format!("[extractZipSafe] Invalid entry name: {name}"));
                }
                out.push(s);
            }
        }
    }
    if out == dest {
        return Ok(dest.to_path_buf());
    }
    if !out.starts_with(dest) {
        return Err(format!(
            "[extractZipSafe] Zip-slip attempt detected and blocked: {name}"
        ));
    }
    Ok(out)
}

fn read_u16le(buf: &[u8], offset: usize) -> Option<u16> {
    let b = buf.get(offset..offset + 2)?;
    Some(u16::from_le_bytes([b[0], b[1]]))
}

fn read_u32le(buf: &[u8], offset: usize) -> Option<u32> {
    let b = buf.get(offset..offset + 4)?;
    Some(u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Build a minimal stored-method zip for the happy path.
    fn build_stored_zip(entries: &[(&str, &[u8])]) -> Vec<u8> {
        let mut out: Vec<u8> = Vec::new();
        let mut central: Vec<u8> = Vec::new();
        let mut offsets = Vec::new();
        for (name, data) in entries {
            offsets.push(out.len() as u32);
            // Local header.
            out.extend_from_slice(&0x04034b50u32.to_le_bytes());
            out.extend_from_slice(&20u16.to_le_bytes()); // version
            out.extend_from_slice(&0u16.to_le_bytes()); // flags
            out.extend_from_slice(&0u16.to_le_bytes()); // method: stored
            out.extend_from_slice(&0u16.to_le_bytes()); // time
            out.extend_from_slice(&0u16.to_le_bytes()); // date
            out.extend_from_slice(&0u32.to_le_bytes()); // crc (not verified, like Node)
            out.extend_from_slice(&(data.len() as u32).to_le_bytes());
            out.extend_from_slice(&(data.len() as u32).to_le_bytes());
            out.extend_from_slice(&(name.len() as u16).to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(name.as_bytes());
            out.extend_from_slice(data);
        }
        for (i, (name, data)) in entries.iter().enumerate() {
            central.extend_from_slice(&0x02014b50u32.to_le_bytes());
            central.extend_from_slice(&20u16.to_le_bytes());
            central.extend_from_slice(&20u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u32.to_le_bytes()); // crc
            central.extend_from_slice(&(data.len() as u32).to_le_bytes());
            central.extend_from_slice(&(data.len() as u32).to_le_bytes());
            central.extend_from_slice(&(name.len() as u16).to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u16.to_le_bytes());
            central.extend_from_slice(&0u32.to_le_bytes()); // attrs
            central.extend_from_slice(&offsets[i].to_le_bytes());
            central.extend_from_slice(name.as_bytes());
        }
        let cd_offset = out.len() as u32;
        out.extend_from_slice(&central);
        // EOCD.
        out.extend_from_slice(&0x06054b50u32.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&((entries.len() as u16).to_le_bytes()));
        out.extend_from_slice(&((entries.len() as u16).to_le_bytes()));
        out.extend_from_slice(&((central.len() as u32).to_le_bytes()));
        out.extend_from_slice(&cd_offset.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out
    }

    #[test]
    fn extracts_stored_entries() {
        let zip = build_stored_zip(&[("index.html", b"<html>hi</html>"), ("a/b.txt", b"nested")]);
        let tmp = tempfile::tempdir().unwrap();
        extract_zip_safe(&zip, tmp.path()).unwrap();
        assert_eq!(
            std::fs::read(tmp.path().join("index.html")).unwrap(),
            b"<html>hi</html>"
        );
        assert_eq!(std::fs::read(tmp.path().join("a/b.txt")).unwrap(), b"nested");
    }

    #[test]
    fn directory_entries_created() {
        let zip = build_stored_zip(&[("dir/", b"")]);
        let tmp = tempfile::tempdir().unwrap();
        extract_zip_safe(&zip, tmp.path()).unwrap();
        assert!(tmp.path().join("dir").is_dir());
    }

    #[test]
    fn zip_slip_blocked() {
        let zip = build_stored_zip(&[("../evil.txt", b"x"), ("inner/../../evil.txt", b"y")]);
        let tmp = tempfile::tempdir().unwrap();
        let err = extract_zip_safe(&zip, tmp.path()).unwrap_err();
        assert!(err.contains("Zip-slip"), "got: {err}");
        assert!(!tmp.path().parent().unwrap().join("evil.txt").exists());
    }

    #[test]
    fn truncated_zip_rejected() {
        let tmp = tempfile::tempdir().unwrap();
        let err = extract_zip_safe(b"not a zip at all", tmp.path()).unwrap_err();
        assert!(err.contains("EOCD not found"));
    }

    #[test]
    fn safe_join_semantics() {
        let dest = Path::new("/tmp/dest");
        assert_eq!(safe_join(dest, "a/b.txt").unwrap(), PathBuf::from("/tmp/dest/a/b.txt"));
        assert_eq!(safe_join(dest, "./x").unwrap(), PathBuf::from("/tmp/dest/x"));
        assert!(safe_join(dest, "../x").is_err());
        assert!(safe_join(dest, "a/../../x").is_err());
    }
}
