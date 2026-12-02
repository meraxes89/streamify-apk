//! Differential parity harness: compares `server-rs` against the Node
//! `/server` oracle over `GET /api/stream/:videoId` with `Range: bytes=0-65535`.

use std::time::Instant;

use serde::Deserialize;

#[derive(Debug, Deserialize)]
struct Corpus {
    case: Vec<CorpusCase>,
}

#[derive(Debug, Deserialize)]
struct CorpusCase {
    video_id: String,
    label: String,
}

#[derive(Debug)]
struct ProbeResult {
    status: u16,
    content_type: String,
    bytes: usize,
    ttfb_ms: u128,
}

#[derive(Debug, Default, Deserialize)]
struct DebugTrace {
    #[serde(default)]
    cache_hit: bool,
    #[serde(default)]
    warmth: String,
    #[serde(default)]
    network_calls: u32,
    #[serde(default)]
    selected_persona: Option<String>,
}

async fn fetch_rust_trace(
    client: &reqwest::Client,
    base_url: &str,
    video_id: &str,
    pin: Option<&str>,
) -> Option<DebugTrace> {
    let url = format!(
        "{}/debug/resolve/{}",
        base_url.trim_end_matches('/'),
        video_id
    );
    let mut req = client.get(&url);
    if let Some(p) = pin {
        req = req.header("X-Streamify-Pin", p);
    }
    let res = req.send().await.ok()?;
    if !res.status().is_success() {
        return None;
    }
    res.json::<DebugTrace>().await.ok()
}

async fn probe(
    client: &reqwest::Client,
    base_url: &str,
    video_id: &str,
    pin: Option<&str>,
) -> ProbeResult {
    let url = format!(
        "{}/api/stream/{}",
        base_url.trim_end_matches('/'),
        video_id
    );
    let t0 = Instant::now();
    let mut req = client.get(&url).header("Range", "bytes=0-65535");
    if let Some(p) = pin {
        req = req.header("X-Streamify-Pin", p);
    }
    match req.send().await {
        Ok(res) => {
            let status = res.status().as_u16();
            let content_type = res
                .headers()
                .get(reqwest::header::CONTENT_TYPE)
                .and_then(|v| v.to_str().ok())
                .unwrap_or("")
                .to_string();
            let body = res.bytes().await.unwrap_or_default();
            ProbeResult {
                status,
                content_type,
                bytes: body.len(),
                ttfb_ms: t0.elapsed().as_millis(),
            }
        }
        Err(_) => ProbeResult {
            status: 0,
            content_type: String::new(),
            bytes: 0,
            ttfb_ms: t0.elapsed().as_millis(),
        },
    }
}

fn parse_arg(args: &[String], flag: &str, default: &str) -> String {
    args.windows(2)
        .find(|w| w[0] == flag)
        .map(|w| w[1].clone())
        .unwrap_or_else(|| default.to_string())
}

#[tokio::main]
async fn main() {
    let args: Vec<String> = std::env::args().collect();
    let corpus_path = parse_arg(&args, "--corpus", "tools/parity/corpus.toml");
    let rust_url = parse_arg(&args, "--rust", "http://127.0.0.1:8080");
    let node_url = parse_arg(&args, "--node", "http://127.0.0.1:8081");
    let pin_val = parse_arg(
        &args,
        "--pin",
        &std::env::var("STREAMIFY_PIN").unwrap_or_default(),
    );
    let pin = if pin_val.is_empty() {
        None
    } else {
        Some(pin_val.as_str())
    };

    let raw = std::fs::read_to_string(&corpus_path).unwrap_or_else(|e| {
        eprintln!("Failed to read corpus {corpus_path}: {e}");
        std::process::exit(2);
    });
    let corpus: Corpus = toml::from_str(&raw).unwrap_or_else(|e| {
        eprintln!("Invalid corpus TOML: {e}");
        std::process::exit(2);
    });

    let client = reqwest::Client::builder()
        .timeout(std::time::Duration::from_secs(20))
        .build()
        .expect("reqwest client");

    println!(
        "{:<14} {:<20} {:<18} {:<18} {:<24} {}",
        "videoId", "label", "node", "rust", "rust_trace", "Δ"
    );
    println!("{}", "-".repeat(104));

    let mut failures = 0usize;
    for c in &corpus.case {
        let (n, r) = tokio::join!(
            probe(&client, &node_url, &c.video_id, pin),
            probe(&client, &rust_url, &c.video_id, pin),
        );
        let trace = fetch_rust_trace(&client, &rust_url, &c.video_id, pin).await;
        let trace_str = match trace {
            Some(t) => format!(
                "{}/net={}/hit={}/{}",
                if t.warmth.is_empty() { "-" } else { &t.warmth },
                t.network_calls,
                t.cache_hit,
                t.selected_persona.as_deref().unwrap_or("-")
            ),
            None => "-".to_string(),
        };
        let ok = n.status == r.status && (n.status >= 400 || (r.bytes > 0 && n.bytes > 0));
        if !ok {
            failures += 1;
        }
        let n_str = format!("{}/{}B/{}ms", n.status, n.bytes, n.ttfb_ms);
        let r_str = format!("{}/{}B/{}ms", r.status, r.bytes, r.ttfb_ms);
        let delta = if ok { "✓" } else { "✗ mismatch" };
        println!(
            "{:<14} {:<20} {:<18} {:<18} {:<24} {}",
            c.video_id, c.label, n_str, r_str, trace_str, delta
        );
    }

    if failures > 0 {
        std::process::exit(1);
    }
}
