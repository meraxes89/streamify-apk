//! HTTP Range header parsing for single-range streaming.
//! 1:1 port of `server/src/lib/range.js`.

/// Parsed single range. `satisfiable: false` mirrors the Node
/// `{ satisfiable: false }` return.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedRange {
    pub start: u64,
    pub end: u64,
    pub length: u64,
    pub content_range: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RangeParseResult {
    /// No (valid-form) range header supplied — serve the full body.
    None,
    /// Header present but malformed/empty — respond 416.
    Unsatisfiable,
    Satisfiable(ParsedRange),
}

/// Parse an HTTP Range header for single-range streaming.
///
/// - Multi-range headers: only the first range is served (Node behavior).
/// - Suffix ranges (`bytes=-500`) resolve to the last N bytes.
/// - Open-ended ranges (`bytes=1000-`) resolve to EOF.
/// - `end` is capped to `total_length - 1`.
pub fn parse_range(range_header: Option<&str>, total_length: u64) -> RangeParseResult {
    let header = match range_header {
        Some(h) if !h.is_empty() => h,
        _ => return RangeParseResult::None,
    };

    // Multi-range: serve only the first range.
    let first_range = header.split(',').next().unwrap_or("").trim();
    // ^bytes=(\d*)-(\d*)$
    let body = match first_range.strip_prefix("bytes=") {
        Some(b) => b,
        None => return RangeParseResult::Unsatisfiable,
    };
    let (start_str, end_str) = match body.split_once('-') {
        Some((s, e)) if !e.contains('-') => (s, e),
        _ => return RangeParseResult::Unsatisfiable,
    };

    if start_str.is_empty() && end_str.is_empty() {
        return RangeParseResult::Unsatisfiable;
    }

    let (start, end) = if start_str.is_empty() {
        // Suffix range: bytes=-500 (last 500 bytes)
        let suffix: u64 = match end_str.parse() {
            Ok(v) => v,
            Err(_) => return RangeParseResult::Unsatisfiable,
        };
        if suffix == 0 {
            return RangeParseResult::Unsatisfiable;
        }
        let start = total_length.saturating_sub(suffix);
        (start, total_length.saturating_sub(1))
    } else if end_str.is_empty() {
        // Open-ended range: bytes=1000-
        let start: u64 = match start_str.parse() {
            Ok(v) => v,
            Err(_) => return RangeParseResult::Unsatisfiable,
        };
        if start >= total_length {
            return RangeParseResult::Unsatisfiable;
        }
        (start, total_length.saturating_sub(1))
    } else {
        // Explicit range: bytes=0-1023
        let start: u64 = match start_str.parse() {
            Ok(v) => v,
            Err(_) => return RangeParseResult::Unsatisfiable,
        };
        let end: u64 = match end_str.parse() {
            Ok(v) => v,
            Err(_) => return RangeParseResult::Unsatisfiable,
        };
        if start > end || start >= total_length {
            return RangeParseResult::Unsatisfiable;
        }
        let end = end.min(total_length.saturating_sub(1));
        (start, end)
    };

    let length = end - start + 1;
    let content_range = format!("bytes {}-{}/{}", start, end, total_length);
    RangeParseResult::Satisfiable(ParsedRange {
        start,
        end,
        length,
        content_range,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sat(header: &str, total: u64) -> ParsedRange {
        match parse_range(Some(header), total) {
            RangeParseResult::Satisfiable(r) => r,
            other => panic!("expected satisfiable, got {:?}", other),
        }
    }

    #[test]
    fn no_header_returns_none() {
        assert_eq!(parse_range(None, 1000), RangeParseResult::None);
        assert_eq!(parse_range(Some(""), 1000), RangeParseResult::None);
    }

    #[test]
    fn safari_probe_bytes_0_1() {
        let r = sat("bytes=0-1", 4_000_000);
        assert_eq!(r.start, 0);
        assert_eq!(r.end, 1);
        assert_eq!(r.length, 2);
        assert_eq!(r.content_range, "bytes 0-1/4000000");
    }

    #[test]
    fn one_kib_range() {
        let r = sat("bytes=0-1023", 4_000_000);
        assert_eq!(r.length, 1024);
        assert_eq!(r.content_range, "bytes 0-1023/4000000");
    }

    #[test]
    fn caps_end_to_total() {
        let r = sat("bytes=0-99999999", 5000);
        assert_eq!(r.end, 4999);
        assert_eq!(r.length, 5000);
    }

    #[test]
    fn suffix_range() {
        let r = sat("bytes=-500", 1000);
        assert_eq!(r.start, 500);
        assert_eq!(r.end, 999);
        assert_eq!(r.length, 500);
    }

    #[test]
    fn suffix_larger_than_total() {
        let r = sat("bytes=-5000", 1000);
        assert_eq!(r.start, 0);
        assert_eq!(r.length, 1000);
    }

    #[test]
    fn open_ended_range() {
        let _r = sat("bytes=1000-", 1000);
        // start >= total -> unsatisfiable
        assert_eq!(parse_range(Some("bytes=1000-"), 1000), RangeParseResult::Unsatisfiable);
        let r2 = sat("bytes=999-", 1000);
        assert_eq!(r2.start, 999);
        assert_eq!(r2.end, 999);
    }

    #[test]
    fn start_beyond_total_unsatisfiable() {
        assert_eq!(parse_range(Some("bytes=2000-3000"), 1000), RangeParseResult::Unsatisfiable);
        assert_eq!(parse_range(Some("bytes=5-3"), 1000), RangeParseResult::Unsatisfiable);
    }

    #[test]
    fn multi_range_uses_first_only() {
        let r = sat("bytes=0-99, 200-299", 1000);
        assert_eq!(r.start, 0);
        assert_eq!(r.end, 99);
    }

    #[test]
    fn malformed_headers_unsatisfiable() {
        assert_eq!(parse_range(Some("bytes="), 1000), RangeParseResult::Unsatisfiable);
        assert_eq!(parse_range(Some("bytes=-"), 1000), RangeParseResult::Unsatisfiable);
        assert_eq!(parse_range(Some("chars=0-5"), 1000), RangeParseResult::Unsatisfiable);
        assert_eq!(parse_range(Some("bytes=abc-def"), 1000), RangeParseResult::Unsatisfiable);
    }
}
