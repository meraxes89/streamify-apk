# server-rs/ — 1:1 Rust port of the Streamify relay server

A tokio + axum application ("streamify-relay" v3.0.0) that is a **drop-in,
black-box replacement** for `server/`: identical HTTP + WebSocket surface,
identical data-plane layering, and compatible on-disk state (SQLite store,
sparse block cache, content-addressed bundles). `server/` (Node) remains the
canonical implementation; this port exists to compile the same relay to a
single static binary that runs on x86_64 Linux servers and Android Termux
(aarch64-linux-android) alike. See [ADR-017](../docs/adr/ADR-017-server-rust-port.md)
for the decision record.

## Parity contract

The black-box spec is `server/test/contract/api-contract.test.js`. The test
bootstraps against `TEST_BASE_URL` (default `http://localhost:3000`) and
only falls back to spawning the Node app when nothing is listening — so
running the Rust binary on the port satisfies the suite:

```bash
# terminal 1 — start the Rust relay (from server-rs/)
cargo run --release            # listens on 0.0.0.0:${STREAMIFY_PORT:-${PORT:-3000}}

# terminal 2 — run the Node contract suite as a black box
cd ../server
npm ci
TEST_BASE_URL=http://localhost:3000 node --test test/contract/api-contract.test.js
```

CI runs exactly this in `.github/workflows/ci-server-rs.yml`
(`contract-blackbox` job).

## Run

```bash
cd server-rs
cargo run --release
# optional: ROOM_PIN / STREAMIFY_PIN protects /api/* behind POST /api/auth/join
# optional: STREAMIFY_TUNNEL=1 or CLOUDFLARE_TUNNEL_TOKEN=<token> (Cloudflare relay)
# optional: STREAMIFY_DISABLE_AUTO_UPDATE=1 (skip the background bundle updater)
cargo test                       # unit + integration suites (offline)
```

Data directories are the same as the Node server (`~/.cache/streamify/server`
on Linux, `STREAMIFY_DATA_DIR` override, Termux-aware), so resolved URLs,
PO tokens and the disk cache are shared between both implementations.

## Endpoints

| Route | Behavior |
|---|---|
| GET /api/health | Task-lag p50/p90/p99 plus admission/coalescer/cache/tier/tunnel telemetry (full Node shape) |
| GET /api/capabilities | 26 capability strings (exact Node list) |
| GET /api/tunnel | Cloudflare Tunnel status, mode (quick/named), and public relay URL |
| GET /api/room/list, /api/room/:roomId | Jam room catalog |
| WS /api/room/:roomId/sync | Room sync over axum's WebSocket layer (backed by tokio-tungstenite): `room_joined`, `sync_ping`→`sync_pong`, 100 ms Opus frame batches (16-byte header, zero-copy `Bytes` fan-out, 64 KiB per-client lag isolation) |
| GET /api/yt/home, /search, /next, /suggest, /browse | InnerTube catalog (identical WEB_REMIX payloads + mappers) |
| GET+POST /api/playlist/scrape | External playlist scraper (Spotify/Apple Music) |
| GET /api/yt/lyrics | YTM ATV timed lyrics + LRCLIB fallback |
| GET /api/yt/thumb | Thumbnail proxy (allowlist-guarded) |
| GET/HEAD /api/stream, /api/stream/:videoId | Stream proxy: resolves via the persona ladder, enforces the upstream host ends with `.googlevideo.com` (403 otherwise), serves HTTP 206 with Content-Range from the 256 KiB sparse block cache |
| GET /api/stream/:videoId/manifest.mpd | DASH MPD (Media3/Shaka) |
| POST /api/stream/prefetch[/cancel], GET .../status | Two-stage prefetch: stage 1 descriptor, stage 2 warms exactly 256 KiB |
| GET / (static) | Serves `public/` (atomic symlink → `bundles/<sha256>/`); precompressed `.br`/`.gz`; `no-store` on index.html; `public, max-age=31536000, immutable` on `.wasm`/`.js`; SPA fallback |

Auth (ROOM_PIN / STREAMIFY_PIN): `POST /api/auth/join` with constant-time
PIN comparison, per-IP rate limiting (10 attempts / 60 s), HttpOnly;
SameSite=Strict cookie (`streamify_pin`), plus Bearer and `x-room-pin`
header support. All `/api/*` routes except `/api/health`,
`/api/capabilities`, and `/api/auth/join` are protected (the room WS
upgrade path is exempt, matching the Node upgrade pipeline).

## The 4-layer stream pipeline

1. **L1 SparseBlockCache** — 256 KiB disk-backed blocks with positional
   pwrite/pread (`.dat` + `.idx` files are byte/format-compatible with the
   Node server), watermark-tracked active fetch windows, debounced index
   persistence, and value-based segmented LRU eviction with water-level
   hysteresis (85% high / 70% low). Cache hits consume zero admission
   permits; ranges ≤ 256 KiB are served via a direct slab read.
2. **L2 StreamCoalescer** — single-flight deduplication for cold misses:
   only the unique leader acquires an admission permit; followers attach to
   the leader's first-block readiness via a `watch` channel (no lost
   wakeups). Refcounted abort when every follower disconnects.
3. **L3 AsyncAdmission** — priority-queued semaphore (playback > seek >
   segment > prefetch; effective score `priority * 1000 - ageMs`),
   global + per-IP limits, bounded queue: saturation → 503 + `Retry-After`,
   queue timeout → 504, client aborts free their slots.
4. **L4 Per-Client Streaming** — every client gets its own independent
   range reader with its own backpressure; **StreamPacer** shapes streams
   > 256 KiB with the 2-phase token bucket (256 KiB burst, 1.75x bitrate
   steady state, 64 KiB ceiling, 16 KiB A-MPDU-aligned quanta, shared
   100 ms pacing wheel); **StreamWatchdog** samples per-stream throughput
   every second, and sustained ≤ 65 kbps for 2 windows evicts the cached
   resolver URL and demotes the persona in the EWMA health ladder.

## YouTube extractor & elite audio

- **Fast plane** (1:1 with the Node ladder): ANDROID → IOS → VISIONOS →
  ANDROID_VR personas posting to `youtubei.googleapis.com` with the same
  payloads/headers; strict elite audio selection Opus 251 → AAC 140 →
  `audio/*`.
- **Resilient plane (innertube-rs 0.12.0)**: prefers
  `get_music_streaming_data` (YTMUSIC client, `container: "webm"` → Opus
  itag 251, 48 kHz, ~140–160 kbps), falling back to full `get_video_info`
  selection (AAC itag 140). Signature deciphering and n-token solving run
  in the crate's embedded QuickJS (`rquickjs`), replacing the Node
  cipher/parser worker clients. The innertube client bootstraps lazily in
  the background so server start never blocks on YouTube.
- **rustypipe-botguard 0.1.2** (PO-token minting) is feature-gated behind
  `--features botguard` because it depends on deno_core (V8), which has no
  aarch64-linux-android prebuilds. Without the feature the resolver
  continues without PO tokens exactly like the Node server does when its
  attest worker fails.
- `rquickjs-sys` can be unified to the `bindgen` path with
  `--features quickjs-bindgen` (requires libclang at build time).

## Build targets

| Target | How | Notes |
|---|---|---|
| x86_64-unknown-linux-gnu | `cargo build --release` | default host build |
| aarch64-linux-android (Termux) | `cargo build --release` inside Termux (rust + `pkg install protobuf` for protoc) | rustls-only TLS stack — no openssl-sys; Termux's protobuf package provides the protoc marker for `protoc-bin-vendored` |
| x86_64 + botguard | `cargo build --release --features botguard` | pulls deno_core (V8) for PO-token minting |

## Verification

- `cargo test` — unit tests for range parsing, admission (fast path /
  503 saturation / 504 timeout / priority ordering / abort), coalescer
  (leader/follower coalescing + metrics), sparse block cache (reads,
  presence, index persistence, eviction), pacer token math (burst /
  steady-state quantum / ceiling), allowlist (domains + SSRF guards),
  bundle gate (WASM magic, Merkle roundtrip + tamper, atomic symlink,
  Ed25519 signature verify incl. tampered-payload and
  corrupted-signature), zip extractor (zip-slip, stored/deflate), EBML
  Opus extraction, mappers (search/next/browse/home snapshots), suggest
  JSONP parsing, lyrics LRC parsing, room clock-sync, plus offline
  integration tests over the full router.
- `cargo clippy` and `cargo fmt --check` run in CI.
- The **contract differential gate** runs the Node `api-contract.test.js`
  suite against BOTH this server and the Node reference (`server/`) in the
  same CI environment and fails only when the Rust relay fails a test the
  Node reference passes. Upstream conditions that affect both servers
  identically — notably YouTube's bot gate on datacenter egress IPs, which
  makes both implementations 502 `/api/stream` resolves with
  "Sign in to confirm you're not a bot" (verified side by side) — pass the
  gate; on a residential/self-hosted runner both servers must pass 21/21.

## Known deviations (documented in ADR-017)

- The SABR/UMP byte-streaming lane (Node `googlevideo` SabrStream) is not
  ported; `is_sabr` descriptors answer 502 with a clear message. Both
  resolver planes resolve progressive URLs for every contract-observable
  path.
- Node's DNS micro-cache (libuv threadpool contention workaround) is not
  needed: resolution runs on tokio's blocking pool and cannot stall the
  runtime (health reports `dnsCacheActive: false`).
- Memory telemetry reports real RSS; the V8 heap fields are shape-only
  zeros. The buffer pool / tier governor are telemetry parity, monitored
  subsets rather than full state machines.
- `eventLoopLagMs` is the tokio task-dispatch lag of a 10 ms ticker — the
  closest analogue of `monitorEventLoopDelay`.
