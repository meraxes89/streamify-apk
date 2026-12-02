//! Hand-rolled query-string parsing (Fastify-compatible: last duplicate
//! wins, `+` decodes to space) and a `encodeURIComponent` equivalent.

use std::collections::HashMap;

/// Percent-decode a URL component (`+` -> space, %XX sequences decoded,
/// invalid sequences passed through verbatim like `decodeURIComponent`'s
/// fallbacks in querystring parsing).
pub fn percent_decode(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        match bytes[i] {
            b'+' => {
                out.push(b' ');
                i += 1;
            }
            b'%' if i + 2 < bytes.len() => {
                let hex = &input[i + 1..i + 3];
                match u8::from_str_radix(hex, 16) {
                    Ok(b) => {
                        out.push(b);
                        i += 3;
                    }
                    Err(_) => {
                        out.push(bytes[i]);
                        i += 1;
                    }
                }
            }
            b => {
                out.push(b);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Parse a raw query string into a map. Later duplicates overwrite earlier
/// ones (Fastify default). Returns an empty map for None.
pub fn parse_query(query: Option<&str>) -> HashMap<String, String> {
    let mut map = HashMap::new();
    let q = match query {
        Some(q) if !q.is_empty() => q,
        _ => return map,
    };
    for pair in q.split('&') {
        if pair.is_empty() {
            continue;
        }
        let (k, v) = match pair.split_once('=') {
            Some((k, v)) => (percent_decode(k), percent_decode(v)),
            None => (percent_decode(pair), String::new()),
        };
        map.insert(k, v);
    }
    map
}

/// Rust equivalent of JS `encodeURIComponent` (unreserved set:
/// `A-Z a-z 0-9 - _ . ! ~ * ' ( )`).
pub fn encode_uri_component(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for &b in input.as_bytes() {
        let unreserved = b.is_ascii_alphanumeric()
            || matches!(b, b'-' | b'_' | b'.' | b'!' | b'~' | b'*' | b'\'' | b'(' | b')');
        if unreserved {
            out.push(b as char);
        } else {
            out.push_str(&format!("%{:02X}", b));
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parse_basic_query() {
        let q = parse_query(Some("q=coldplay&gl=IN&stage=2"));
        assert_eq!(q.get("q").map(String::as_str), Some("coldplay"));
        assert_eq!(q.get("gl").map(String::as_str), Some("IN"));
        assert_eq!(q.get("stage").map(String::as_str), Some("2"));
    }

    #[test]
    fn last_duplicate_wins() {
        let q = parse_query(Some("a=1&a=2"));
        assert_eq!(q.get("a").map(String::as_str), Some("2"));
    }

    #[test]
    fn decodes_plus_and_percent() {
        let q = parse_query(Some("q=cold+play%2Fx"));
        assert_eq!(q.get("q").map(String::as_str), Some("cold play/x"));
    }

    #[test]
    fn empty_and_missing() {
        assert!(parse_query(None).is_empty());
        assert!(parse_query(Some("")).is_empty());
    }

    #[test]
    fn encode_uri_component_matches_js() {
        assert_eq!(encode_uri_component("coldplay"), "coldplay");
        assert_eq!(encode_uri_component("a b/c"), "a%20b%2Fc");
        assert_eq!(encode_uri_component("héllo"), "h%C3%A9llo");
        assert_eq!(
            encode_uri_component("-_.!~*'()"),
            "-_.!~*'()"
        );
        assert_eq!(encode_uri_component("https://i.ytimg.com/vi/abc/hq.jpg"), "https%3A%2F%2Fi.ytimg.com%2Fvi%2Fabc%2Fhq.jpg");
    }

    #[test]
    fn roundtrip() {
        let s = "Cgtnelk4ZmJWMXN4cyjpmYi9BjIKCgJERRIEEgAgNA%3D%3D";
        let q = parse_query(Some(&format!("token={}", s)));
        assert_eq!(q.get("token").map(String::as_str), Some("Cgtnelk4ZmJWMXN4cyjpmYi9BjIKCgJERRIEEgAgNA=="));
    }
}
