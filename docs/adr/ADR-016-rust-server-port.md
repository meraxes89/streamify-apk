# ADR-016: 1:1 Rust Port of the Node Relay (`server-rs`)
* Status: Proposed
* Date: 2026-12-01
* Verified against: 840667f

## Context

`server/` is a single-process Fastify 5 modular monolith (S21): a YouTube
Music relay (catalog, lyrics, thumbnails, range-streamed audio), a
multi-room synchronized audio broadcaster, and a content-addressed,
Merkle-verified Compose-wasmJs bundle delivery plane. It runs on desktop
Linux/macOS/Windows and on Android via Termux.

Forces at decision time:

1. **Node 20+ runtime requirement on Android.** Termux ships a Node
   package, but it is heavy (V8 heap, ~90 MB RSS at idle) for a phone
   that should mostly serve bytes and sleep.
2. **Zero media bytes in the JS heap** (S21 "known limits") is enforced
   by constant engineering — `pwrite`/`pread` shims, worker pools, FFI
   (koffi), buffer arenas. A Rust runtime expresses the same data plane
   natively.
3. **Pure-Rust TLS is mandatory for Termux cross-builds.** No
   `openssl-sys` anywhere in the dependency tree keeps
   `aarch64-linux-android` builds a plain `cargo build --target` away.
4. **The Node contract suite must keep passing unmodified.**
   `server/test/contract/api-contract.test.js` drives real YouTube
   traffic and treats the server as a black box via `TEST_BASE_URL`; the
   Rust port must be indistinguishable at that boundary.
5. **`/server` and `/core` are frozen.** The port lands as a new
   sibling (`server-rs/`); the Node implementation remains the reference
   and production path until the port is promoted.

## Decision

Add `server-rs/` — a 1:1 Rust port of the Node relay using
**tokio + axum + tower-style middleware + reqwest (rustls,
webpki-roots)**, validated against the unmodified Node contract suite.

### Stack

| Concern | Node (`server/`) | Rust (`server-rs/`) |
|---|---|---|
| Runtime / HTTP | Fastify 5 + undici | tokio + axum (hyper-util auto HTTP/1+2, WS upgrades) |
| TLS | Node (openssl) | reqwest `rustls-tls-webpki-roots` — **no openssl-sys in the tree** |
| YouTube extraction | raw InnerTube JSON + personas | **innertube-rs 0.12.0** (QuickJS player deciphering via `rquickjs-sys` with the `bindgen` feature) |
| Attestation (PO tokens) | worker + BotGuard JS | `rustypipe-botguard 0.1.2` behind the **`botguard` feature** (x86_64 Linux only — v8 has no aarch64-linux-android prebuilt) |
| Persistence | `node:sqlite` | rusqlite (bundled) |
| WebSocket rooms | hand-rolled RFC 6455 | axum `ws` (tokio-tungstenite transport) |
| Static delivery | `@fastify/static` (precompressed) | custom handler with `.br`/`.gz` negotiation + SPA fallback |

### Data plane (ported layer for layer)

1. **L1 `SparseBlockCache`** — 256 KiB disk-backed blocks (`.dat` +
   `.idx`), positional `pwrite`/`pread`, `ActiveFetch` watermarks via
   `tokio::sync::watch`, segmented-LRU eviction with 85 %/70 % water
   hysteresis. Cache hits consume zero admission permits; ranges
   `<= 256 KiB` are served with direct reads.
2. **L2 `StreamCoalescer`** — single-flight join per
   `(videoId, itag, startBlock)`; followers attach to the leader's
   first-block readiness without permits; refcounted abort when all
   followers disconnect pre-cache.
3. **L3 `AsyncAdmission`** — priority queue (playback > seek > segment >
   prefetch), global cap = profile max streams, per-IP cap 4, bounded
   queue 64 → 503 + `Retry-After: 2`, 8 s queue timeout → 504.
4. **L4 per-client streaming** — independent range readers, the
   2-phase token-bucket **pacer** (256 KiB burst, 16 KiB quanta,
   shared 100 ms pacing wheel), and the **watchdog** (2 consecutive 1 s
   windows ≤ 65 kbps → demote persona + evict the resolved URL).
5. **Resolver** — mandated elite-audio policy: YTMUSIC
   `get_music_streaming_data(container: "webm")` → Opus itag 251, with
   the WEB-player `get_video_info` → itag 140 AAC fallback; descriptor
   LRU + SQLite cache with `expire`-param parsing and a 60 s floor TTL.
6. **Rooms** — the same wire protocol: `room_joined` / `track_started` /
   `playback_paused` / `playback_resumed` JSON control frames,
   `sync_ping` → `sync_pong` 4-timestamp monotonic clock sync, and 100 ms
   binary batches (16-byte header: i64 playoutAtNs, u32 sequenceId,
   codecFlags 0x01, frameCount, 2 reserved bytes; u16 BE length table;
   Opus packets) with per-client 64 KiB lag isolation.
7. **Bundle plane** — WASM `\0asm\1\0\0\0` magic gate, the exact
   `"{relPath}:{sha256}"` Merkle root over sorted files, Ed25519
   `verifyManifestSignature` (unit-tested, parity with Node), the
   placeholder degraded boot path, the atomic `public` symlink, and the
   background GitHub-Releases updater (SHA256SUMS pinning, zip-slip
   guard, keep-3 GC, single-flight lockfile).

### Behavior deltas (documented, contract-invisible)

* **SABR byte-streaming** (googlevideo UMP): not ported. The
  innertube-rs resolver always yields progressive itag-251/140 URLs for
  music content, so descriptors are never `isSabr`; the DASH
  `manifest.mpd` generator is ported 1:1. Wiring a UMP/SABR engine in
  Rust is follow-up work if progressive URLs regress.
* **EBML stream parse**: Node's `extractFromStream` re-parses the whole
  accumulated buffer per chunk (re-yielding already-extracted frames —
  a defect). The port uses a parse cursor so each Opus frame is yielded
  exactly once.
* **`gl` region**: catalog routes accept the parameter and keep the
  Node cache-key semantics; the shared innertube session is `IN` (a
  per-`gl` session pool exists but is not hot-swapped per request).
* **Runtime-lag telemetry**: Node measures V8 event-loop delay; the
  port measures tokio tick tardiness (same shape: min/max/mean/p50/p90/
  p99, same 30 ms prefetch preemption threshold).
* **Node P2 `rawBuf`** pre-serialized JSON responses are preserved via
  cached response bodies (strings), served with the same
  `application/json; charset=utf-8` header.
* The Node `cipher/attest/parser` worker threads are subsumed by
  innertube-rs (QuickJS deciphering) and the optional botguard feature.

### Testing strategy

* **Unit + integration tests** for every load-bearing component:
  cache (block math, index round-trip, watermark waits, eviction),
  coalescer (single-flight, leader/follower metrics), admission
  (priority order, saturation, timeout, abort, per-IP), pacer (burst,
  steady tokens, quanta, ending drain), range parsing, thumbnail
  allowlist (SSRF), bundle gate (magic, Merkle, atomic symlink,
  placeholder), zip extraction (zip-slip), semver, clock-sync math,
  EBML/Opus extraction, auth (constant-time, rate window, cookie /
  Bearer / header), and a mock-upstream integration test for the L1/L2
  pipeline.
* **The unmodified Node contract suite** runs in CI against the running
  Rust binary (`TEST_BASE_URL=http://127.0.0.1:3000 node --test
  server/test/contract/api-contract.test.js`), proving black-box
  parity on health, catalog, queue, lyrics, thumbnail, stream/range,
  and room endpoints.

## Alternatives considered and rejected

* **Reuse the Node server and only port the data plane as a sidecar** —
  rejected: two runtimes, two deployment stories, no Termux win.
* **rustypipe as the extraction engine** — rejected: the port
  specification mandates innertube-rs 0.12.0 with the QuickJS
  decipherer; rustypipe's model would diverge from the tested innertube
  behavior.
* **openssl-backed TLS** — rejected: breaks the
  aarch64-linux-android (Termux) target that needs pure-Rust TLS.
* **tower-http `ServeDir` for static delivery** — rejected: the
  precompressed negotiation, immutable cache headers, SPA fallback, and
  `/api` 404 body are pinned by Node behavior; a bespoke handler keeps
  them exact.

## Consequences

* The Node server remains the production path; `server-rs/` is
  additive, CI-validated, and independently runnable
  (`cargo run --release` in `server-rs/`, or cross-built for Termux).
* `botguard` is a non-default feature, enabled only for x86_64 Linux
  CI checks; android cross-builds must pass `--no-default-features`.
* New capability surface (e.g., SABR/UMP byte streaming) added to the
  Node server later requires a matching port PR; the ADR pins the
  module map for that work.
* Maintenance cost: two implementations of the same contract until a
  promotion decision (a future ADR when/if the Node server is retired).
