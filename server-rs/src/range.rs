//! Port of `server/src/lib/range.js` — HTTP `Range` header parsing for
//! single-range streaming.

/// A parsed, satisfiable single range.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SatisfiableRange {
    pub start: u64,
    pub end: u64,
    pub length: u64,
    pub content_range: String,
}

/// Result of parsing a `Range` header against a known total length.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ParsedRange {
    /// No `Range` header supplied.
    None,
    /// Header present but syntactically invalid / unsatisfiable.
    Unsatisfiable,
    /// A usable single range (multi-range requests serve only the first).
    Range(SatisfiableRange),
}

/// Parse an HTTP Range header for single-range streaming.
///
/// * Multi-range: serve only the first range (Node behavior).
/// * Suffix range `bytes=-500` → last 500 bytes.
/// * Open range `bytes=1000-` → to end of content.
/// * `end` is capped to `total_length - 1`.
pub fn parse_range(range_header: Option<&str>, total_length: u64) -> ParsedRange {
    let Some(range_header) = range_header else {
        return ParsedRange::None;
    };
    if range_header.is_empty() {
        return ParsedRange::None;
    }

    // Multi-range: serve only the first range.
    let first_range = range_header.split(',').next().unwrap_or("").trim();
    // ^bytes=(\d*)-(\d*)$
    let body = match first_range.strip_prefix("bytes=") {
        Some(b) => b,
        None => return ParsedRange::Unsatisfiable,
    };
    let (start_str, end_str) = match body.split_once('-') {
        Some((s, e)) if !s.is_empty() || !e.is_empty() => (s, e),
        _ => return ParsedRange::Unsatisfiable,
    };
    // Any trailing junk makes the header malformed (the JS regex is anchored).
    if !end_str.is_empty() && !end_str.bytes().all(|b| b.is_ascii_digit()) {
        return ParsedRange::Unsatisfiable;
    }
    if !start_str.is_empty() && !start_str.bytes().all(|b| b.is_ascii_digit()) {
        return ParsedRange::Unsatisfiable;
    }

    if start_str.is_empty() && end_str.is_empty() {
        return ParsedRange::Unsatisfiable;
    }

    let (start, end) = if start_str.is_empty() {
        // Suffix range: bytes=-500 (last 500 bytes)
        let suffix: u64 = end_str.parse().unwrap_or(0);
        if suffix == 0 {
            return ParsedRange::Unsatisfiable;
        }
        (total_length.saturating_sub(suffix), total_length.saturating_sub(1))
    } else if end_str.is_empty() {
        // Open-ended range: bytes=1000-
        let start: u64 = start_str.parse().unwrap_or(u64::MAX);
        if start >= total_length {
            return ParsedRange::Unsatisfiable;
        }
        (start, total_length.saturating_sub(1))
    } else {
        // Explicit range: bytes=0-1023
        let start: u64 = start_str.parse().unwrap_or(u64::MAX);
        let end: u64 = end_str.parse().unwrap_or(u64::MAX);
        if start > end || start >= total_length {
            return ParsedRange::Unsatisfiable;
        }
        (start, end.min(total_length.saturating_sub(1)))
    };

    let length = end - start + 1;
    let content_range = format!("bytes {start}-{end}/{total_length}");
    ParsedRange::Range(SatisfiableRange {
        start,
        end,
        length,
        content_range,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn no_header() {
        assert_eq!(parse_range(None, 1000), ParsedRange::None);
        assert_eq!(parse_range(Some(""), 1000), ParsedRange::None);
    }

    #[test]
    fn explicit_range() {
        match parse_range(Some("bytes=0-1"), 1000) {
            ParsedRange::Range(r) => {
                assert_eq!((r.start, r.end, r.length), (0, 1, 2));
                assert_eq!(r.content_range, "bytes 0-1/1000");
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn end_capped_to_total() {
        match parse_range(Some("bytes=990-5000"), 1000) {
            ParsedRange::Range(r) => {
                assert_eq!((r.start, r.end), (990, 999));
                assert_eq!(r.length, 10);
            }
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn suffix_range() {
        match parse_range(Some("bytes=-500"), 1000) {
            ParsedRange::Range(r) => {
                assert_eq!((r.start, r.end, r.length), (500, 999, 500));
            }
            other => panic!("unexpected {other:?}"),
        }
        // suffix larger than total → clamped to whole content
        match parse_range(Some("bytes=-5000"), 1000) {
            ParsedRange::Range(r) => assert_eq!(r.start, 0),
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn open_range() {
        match parse_range(Some("bytes=1000-"), 1000) {
            ParsedRange::Unsatisfiable => {}
            other => panic!("unexpected {other:?}"),
        }
        match parse_range(Some("bytes=100-"), 1000) {
            ParsedRange::Range(r) => assert_eq!((r.start, r.end), (100, 999)),
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn multi_range_serves_first_only() {
        match parse_range(Some("bytes=0-99,200-299"), 1000) {
            ParsedRange::Range(r) => assert_eq!((r.start, r.end), (0, 99)),
            other => panic!("unexpected {other:?}"),
        }
    }

    #[test]
    fn malformed() {
        assert_eq!(parse_range(Some("bytes="), 1000), ParsedRange::Unsatisfiable);
        assert_eq!(parse_range(Some("bytes=a-b"), 1000), ParsedRange::Unsatisfiable);
        assert_eq!(parse_range(Some("bytes=5-2"), 1000), ParsedRange::Unsatisfiable);
        assert_eq!(
            parse_range(Some("bytes=1000-1001"), 1000),
            ParsedRange::Unsatisfiable
        );
        assert_eq!(parse_range(Some("chunks=0-1"), 1000), ParsedRange::Unsatisfiable);
        assert_eq!(parse_range(Some("bytes=-0"), 1000), ParsedRange::Unsatisfiable);
    }
}
