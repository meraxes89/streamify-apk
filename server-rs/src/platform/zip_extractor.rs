//! Safe ZIP extraction with zip-slip prevention and per-entry size caps.
//! 1:1 port of `server/src/platform/zip-extractor.mjs` (EOCD scan, central
//! directory walk, stored + deflate entries, positional-accurate local
//! header data offsets).

use std::fs;
use std::io::Read;
use std::path::{Path, PathBuf};

use flate2::read::DeflateDecoder;

/// 100 MiB safety cap per file.
pub const MAX_ENTRY_SIZE: u64 = 100 * 1024 * 1024;

fn u16le(buf: &[u8], off: usize) -> u16 {
    u16::from_le_bytes([buf[off], buf[off + 1]])
}

fn u32le(buf: &[u8], off: usize) -> u32 {
    u32::from_le_bytes([buf[off], buf[off + 1], buf[off + 2], buf[off + 3]])
}

fn sanitized_target(dest_dir: &Path, file_name: &str) -> Option<PathBuf> {
    // Absolute paths escape the destination (Node path.resolve behavior).
    if file_name.starts_with('/') {
        return None;
    }
    // ZIP-SLIP GUARD: normalize and reject escapes.
    let mut target = dest_dir.to_path_buf();
    let mut clean = true;
    for component in file_name.replace('\\', "/").split('/') {
        match component {
            "" | "." => {}
            ".." => {
                clean = false;
                break;
            }
            other => {
                // Guard against NUL and other filesystem-hostile bytes.
                if other.contains('\0') {
                    clean = false;
                    break;
                }
                target.push(other);
            }
        }
    }
    if clean {
        Some(target)
    } else {
        None
    }
}

/// Parse a ZIP archive buffer and extract files safely to `dest_dir`:
/// - zip-slip prevention (no entry escapes dest_dir);
/// - max uncompressed entry size (zip-bomb mitigation);
/// - stored (0) and deflated (8) entries only.
pub fn extract_zip_safe(zip_buffer: &[u8], dest_dir: &Path) -> Result<(), String> {
    let resolved_dest = dest_dir.to_path_buf();
    fs::create_dir_all(&resolved_dest)
        .map_err(|e| format!("[extractZipSafe] mkdir dest failed: {}", e))?;

    // Find the End of Central Directory (EOCD) record (0x06054b50),
    // searching backwards within the last 64 KiB + 22 bytes.
    if zip_buffer.len() < 22 {
        return Err("[extractZipSafe] Invalid ZIP archive: too small".into());
    }
    let scan_start = zip_buffer.len().saturating_sub(65558);
    let mut eocd_offset: Option<usize> = None;
    let mut i = zip_buffer.len() - 22;
    loop {
        if i + 4 <= zip_buffer.len() && u32le(zip_buffer, i) == 0x06054b50 {
            eocd_offset = Some(i);
            break;
        }
        if i == scan_start {
            break;
        }
        i -= 1;
    }
    let eocd_offset = eocd_offset
        .ok_or_else(|| "[extractZipSafe] Invalid ZIP archive: EOCD not found".to_string())?;

    let cd_total_entries = u16le(zip_buffer, eocd_offset + 10) as usize;
    let cd_offset = u32le(zip_buffer, eocd_offset + 16) as usize;

    let mut current_cd_offset = cd_offset;
    for _ in 0..cd_total_entries {
        if current_cd_offset + 46 > zip_buffer.len()
            || u32le(zip_buffer, current_cd_offset) != 0x02014b50
        {
            return Err(format!(
                "[extractZipSafe] Corrupt Central Directory entry at offset {}",
                current_cd_offset
            ));
        }

        let compression_method = u16le(zip_buffer, current_cd_offset + 10);
        let compressed_size = u32le(zip_buffer, current_cd_offset + 20) as usize;
        let uncompressed_size = u32le(zip_buffer, current_cd_offset + 24) as u64;
        let file_name_length = u16le(zip_buffer, current_cd_offset + 28) as usize;
        let extra_field_length = u16le(zip_buffer, current_cd_offset + 30) as usize;
        let file_comment_length = u16le(zip_buffer, current_cd_offset + 32) as usize;
        let local_header_offset = u32le(zip_buffer, current_cd_offset + 42) as usize;

        let name_start = current_cd_offset + 46;
        let name_end = name_start + file_name_length;
        if name_end > zip_buffer.len() {
            return Err("[extractZipSafe] Corrupt Central Directory entry name".into());
        }
        let file_name = String::from_utf8_lossy(&zip_buffer[name_start..name_end]).to_string();

        let target_path = sanitized_target(&resolved_dest, &file_name).ok_or_else(|| {
            format!(
                "[extractZipSafe] Zip-slip attempt detected and blocked: {}",
                file_name
            )
        })?;

        if uncompressed_size > MAX_ENTRY_SIZE {
            return Err(format!(
                "[extractZipSafe] Oversized ZIP entry blocked: {} ({} bytes)",
                file_name, uncompressed_size
            ));
        }

        current_cd_offset += 46 + file_name_length + extra_field_length + file_comment_length;

        let is_dir = file_name.ends_with('/') || file_name.ends_with('\\');
        if is_dir {
            fs::create_dir_all(&target_path)
                .map_err(|e| format!("[extractZipSafe] mkdir failed: {}", e))?;
            continue;
        }

        // Local file header for the data offset.
        if local_header_offset + 30 > zip_buffer.len()
            || u32le(zip_buffer, local_header_offset) != 0x04034b50
        {
            return Err(format!(
                "[extractZipSafe] Corrupt local file header for {}",
                file_name
            ));
        }
        let local_file_name_length = u16le(zip_buffer, local_header_offset + 26) as usize;
        let local_extra_length = u16le(zip_buffer, local_header_offset + 28) as usize;
        let data_start = local_header_offset + 30 + local_file_name_length + local_extra_length;
        let data_end = data_start + compressed_size;
        if data_end > zip_buffer.len() {
            return Err(format!(
                "[extractZipSafe] Data for {} exceeds archive bounds",
                file_name
            ));
        }
        let raw_data = &zip_buffer[data_start..data_end];

        let file_data: Vec<u8> = match compression_method {
            0 => raw_data.to_vec(),
            8 => {
                // The declared size is attacker-controlled. Bound the actual
                // inflate with take() so a false small declaration cannot
                // grow the buffer without limit (zip bomb).
                let cap = uncompressed_size.min(MAX_ENTRY_SIZE);
                let mut decoder = DeflateDecoder::new(raw_data).take(cap + 1);
                let mut out = Vec::with_capacity(cap as usize);
                decoder
                    .read_to_end(&mut out)
                    .map_err(|e| format!("[extractZipSafe] inflate failed for {}: {}", file_name, e))?;
                out
            }
            other => {
                return Err(format!(
                    "[extractZipSafe] Unsupported compression method {} for {}",
                    other, file_name
                ))
            }
        };

        if file_data.len() as u64 > MAX_ENTRY_SIZE
            || (compression_method == 8 && file_data.len() as u64 > uncompressed_size)
        {
            return Err(format!(
                "[extractZipSafe] Oversized inflated ZIP entry blocked: {}",
                file_name
            ));
        }

        if let Some(parent) = target_path.parent() {
            fs::create_dir_all(parent)
                .map_err(|e| format!("[extractZipSafe] mkdir failed: {}", e))?;
        }
        fs::write(&target_path, &file_data)
            .map_err(|e| format!("[extractZipSafe] write failed: {}", e))?;
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn crc32_zip_entry(name: &str, data: &[u8]) -> Vec<u8> {
        // Build a stored (method 0) zip with one entry.
        let crc = crc32(data);
        let mut out = Vec::new();
        // Local header
        out.extend_from_slice(&0x04034b50u32.to_le_bytes());
        out.extend_from_slice(&20u16.to_le_bytes()); // version
        out.extend_from_slice(&0u16.to_le_bytes()); // flags
        out.extend_from_slice(&0u16.to_le_bytes()); // method: stored
        out.extend_from_slice(&0u16.to_le_bytes()); // mtime
        out.extend_from_slice(&0u16.to_le_bytes()); // mdate
        out.extend_from_slice(&crc.to_le_bytes());
        out.extend_from_slice(&(data.len() as u32).to_le_bytes()); // compressed size (u32)
        out.extend_from_slice(&(data.len() as u32).to_le_bytes()); // uncompressed size (u32)
        out.extend_from_slice(&(name.len() as u16).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes()); // extra len
        out.extend_from_slice(name.as_bytes());
        out.extend_from_slice(data);
        // Central directory
        out.extend_from_slice(&0x02014b50u32.to_le_bytes());
        out.extend_from_slice(&20u16.to_le_bytes()); // version made by
        out.extend_from_slice(&20u16.to_le_bytes()); // version needed
        out.extend_from_slice(&0u16.to_le_bytes()); // flags
        out.extend_from_slice(&0u16.to_le_bytes()); // method
        out.extend_from_slice(&0u16.to_le_bytes()); // mtime
        out.extend_from_slice(&0u16.to_le_bytes()); // mdate
        out.extend_from_slice(&crc.to_le_bytes());
        out.extend_from_slice(&(data.len() as u32).to_le_bytes());
        out.extend_from_slice(&(data.len() as u32).to_le_bytes());
        out.extend_from_slice(&(name.len() as u16).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes()); // extra
        out.extend_from_slice(&0u16.to_le_bytes()); // comment
        out.extend_from_slice(&0u16.to_le_bytes()); // disk
        out.extend_from_slice(&0u16.to_le_bytes()); // internal attrs
        out.extend_from_slice(&0u32.to_le_bytes()); // external attrs
        out.extend_from_slice(&0u32.to_le_bytes()); // local offset = 0
        out.extend_from_slice(name.as_bytes());
        // EOCD
        out.extend_from_slice(&0x06054b50u32.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes()); // disk
        out.extend_from_slice(&0u16.to_le_bytes()); // cd disk
        out.extend_from_slice(&1u16.to_le_bytes()); // entries on disk
        out.extend_from_slice(&1u16.to_le_bytes()); // total entries
        let cd_size = 46 + name.len();
        out.extend_from_slice(&(cd_size as u32).to_le_bytes());
        let cd_offset = 30 + name.len() + data.len();
        out.extend_from_slice(&(cd_offset as u32).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes()); // comment len
        out
    }

    fn crc32(data: &[u8]) -> u32 {
        // Standard CRC-32 (not verified by the extractor, but kept for
        // well-formed archives).
        let mut crc: u32 = 0xFFFFFFFF;
        for &b in data {
            crc ^= b as u32;
            for _ in 0..8 {
                if crc & 1 != 0 {
                    crc = (crc >> 1) ^ 0xEDB88320;
                } else {
                    crc >>= 1;
                }
            }
        }
        crc ^ 0xFFFFFFFF
    }

    #[test]
    fn extracts_stored_entries() {
        let dir = tempfile::tempdir().unwrap();
        let zip = crc32_zip_entry("index.html", b"<html>hi</html>");
        extract_zip_safe(&zip, dir.path()).unwrap();
        assert_eq!(
            std::fs::read_to_string(dir.path().join("index.html")).unwrap(),
            "<html>hi</html>"
        );
    }

    #[test]
    fn extracts_nested_directories() {
        let dir = tempfile::tempdir().unwrap();
        let zip = crc32_zip_entry("assets/app.js", b"console.log(1)");
        extract_zip_safe(&zip, dir.path()).unwrap();
        assert_eq!(
            std::fs::read_to_string(dir.path().join("assets/app.js")).unwrap(),
            "console.log(1)"
        );
    }

    #[test]
    fn blocks_zip_slip() {
        let dir = tempfile::tempdir().unwrap();
        let zip = crc32_zip_entry("../evil.txt", b"pwned");
        let err = extract_zip_safe(&zip, dir.path()).unwrap_err();
        assert!(err.contains("Zip-slip"), "unexpected error: {}", err);
        assert!(!dir.path().parent().unwrap().join("evil.txt").exists());
    }

    #[test]
    fn blocks_absolute_path_slip() {
        let dir = tempfile::tempdir().unwrap();
        let zip = crc32_zip_entry("/etc/passwd", b"x");
        let err = extract_zip_safe(&zip, dir.path()).unwrap_err();
        assert!(err.contains("Zip-slip"));
    }

    #[test]
    fn rejects_garbage() {
        let dir = tempfile::tempdir().unwrap();
        assert!(extract_zip_safe(b"not a zip", dir.path()).is_err());
        assert!(extract_zip_safe(b"", dir.path()).is_err());
    }

    fn deflate_zip_entry_with_declared_size(name: &str, payload: &[u8], declared: u32) -> Vec<u8> {
        use std::io::Write as _;
        use flate2::write::DeflateEncoder;

        let mut encoder = DeflateEncoder::new(Vec::new(), flate2::Compression::best());
        encoder.write_all(payload).unwrap();
        let compressed = encoder.finish().unwrap();
        let mut out = Vec::new();
        out.extend_from_slice(&0x04034b50u32.to_le_bytes());
        out.extend_from_slice(&20u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&8u16.to_le_bytes()); // method: deflate
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u32.to_le_bytes()); // crc (not checked by extractor)
        out.extend_from_slice(&(compressed.len() as u32).to_le_bytes());
        out.extend_from_slice(&declared.to_le_bytes()); // deliberately false
        out.extend_from_slice(&(name.len() as u16).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(name.as_bytes());
        out.extend_from_slice(&compressed);
        out.extend_from_slice(&0x02014b50u32.to_le_bytes());
        out.extend_from_slice(&20u16.to_le_bytes());
        out.extend_from_slice(&20u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&8u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u32.to_le_bytes());
        out.extend_from_slice(&(compressed.len() as u32).to_le_bytes());
        out.extend_from_slice(&declared.to_le_bytes());
        out.extend_from_slice(&(name.len() as u16).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u32.to_le_bytes());
        out.extend_from_slice(&0u32.to_le_bytes());
        out.extend_from_slice(name.as_bytes());
        out.extend_from_slice(&0x06054b50u32.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes());
        out.extend_from_slice(&1u16.to_le_bytes());
        out.extend_from_slice(&((46 + name.len()) as u32).to_le_bytes());
        out.extend_from_slice(&((30 + name.len() + compressed.len()) as u32).to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out
    }

    #[test]
    fn deflate_bomb_with_false_declared_size_is_blocked() {
        let dir = tempfile::tempdir().unwrap();
        // Declares 1 byte but inflates to 2 MiB of zeros.
        let zip = deflate_zip_entry_with_declared_size("bomb.bin", &vec![0u8; 2 * 1024 * 1024], 1);
        let err = extract_zip_safe(&zip, dir.path()).unwrap_err();
        assert!(err.contains("Oversized inflated"), "unexpected error: {}", err);
    }

    #[test]
    fn extraction_refuses_oversized_declared_entries() {
        let dir = tempfile::tempdir().unwrap();
        let mut zip = crc32_zip_entry("big.bin", b"data");
        // Patch the uncompressed size in the central directory to 1 GiB.
        // Find the CD (second occurrence of 0x02014b50).
        let cd_pos = zip
            .windows(4)
            .rposition(|w| w == 0x02014b50u32.to_le_bytes())
            .unwrap();
        let size_off = cd_pos + 24;
        zip[size_off..size_off + 4].copy_from_slice(&(200 * 1024 * 1024u32).to_le_bytes());
        let err = extract_zip_safe(&zip, dir.path()).unwrap_err();
        assert!(err.contains("Oversized"));
    }
}
