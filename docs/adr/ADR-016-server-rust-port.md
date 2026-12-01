# ADR-016: 1:1 Rust port of the relay server (`server-rs/`)
* Status: Accepted
* Date: 2026-12-01
* Verified against: 7479a20a1c6e39a7d277e8537ac470a512c77fe0

## Context

`server/` is the Fastify 5 relay ("streamify-relay" v3.0.0): a single-process
monolith with six vertical slices (auth, catalog, lyrics, room, stream,
thumb), a four-layer stream data plane (L1 sparse block cache → L2
coalescer → L3 admission → L4 pacing/watchdog), content-addressed
wasmJs bundle delivery, and an optional Cloudflare tunnel. S21 pins its
non-goals: no microservices, no Redis, no cluster orchestration, and zero
media bytes in the JS heap.

Two forces pushed toward a Rust sibling without retiring the Node server:

1. **Deployment surface.** The relay is expected to run both on plain
   x86_64 Linux hosts and on Android via Termux
   (`aarch64-linux-android`). The Node path needs a runtime install and
   careful V8 heap flagging per profile (`src/boot/streamify.mjs`); a
   static Rust binary cross-compiles to both targets with no runtime and
   no OpenSSL dependency (rustls only).
2. **Data-plane hard guarantees.** The 256 KiB sparse block cache,
   single-flight coalescing, priority admission, token-bucket pacing, and
   watchdog eviction are all *latency and memory shape* contracts. Rust's
   ownership model makes the "zero media bytes in the managed heap" rule
   structural rather than aspirational, and makes per-client independent
   range readers (each with its own backpressure) a type-level property.

The black-box behavioral contract already exists:
`server/test/contract/api-contract.test.js` starts from `TEST_BASE_URL`
(default `http://localhost:3000`) and only spawns the Node app as a
fallback when nothing is listening. A second implementation that keeps
that suite green without touching `server/` is therefore *verifiable*
1:1 parity, which is exactly what this change delivers.

Alternatives rejected:

- **Rewriting `server/` in place** — violates the "don't destabilize the
  shipped relay" constraint and the repo's small-PR discipline.
- **A sidecar/HTTP-proxy hybrid** (Node keeps the data plane, Rust adds
  endpoints) — two processes, double the failure modes, and no
  cross-compile benefit for the hot path.
- **yt-dlp / external subprocess extraction** — `server/`'s
  architecture plan forbids subprocess extraction (the Node server
  replaced that design); `innertube-rs`'s embedded QuickJS decipherer
  keeps the single-process property.

## Decision

Add `/server-rs` at the repo root: a 1:1 Rust port of `/server` using
**tokio + axum + tower-http + reqwest (rustls-tls-webpki-roots, no
openssl-sys)**, with `server/` untouched and still canonical.

1. **HTTP/WS parity.** Every route, status code, header, and JSON shape is
   ported file-for-file (`src/routes/*` ↔ `server/src/slices/*/routes.js`):
   PIN auth (constant-time compare, 10/60 s per-IP limiting, HttpOnly +
   SameSite=Strict cookie, Bearer + `x-room-pin`), health/capabilities (26
   exact capability strings), tunnel, catalog (identical InnerTube
   payloads + mappers), lyrics (YTM ATV + LRCLIB), thumb proxy (same
   allowlist), the stream endpoints, the two-stage prefetch API, and the
   room WebSocket sync (axum's WS layer, which is implemented on
   tokio-tungstenite). Static delivery keeps the precompressed `.br`/`.gz`
   negotiation, `no-store` on index.html, immutable 1-year caching on
   `.wasm`/`.js`, and the SPA fallback.
2. **The 4-layer data plane** is ported behavior-for-behavior
   (`src/stream/*` ↔ `server/src/slices/stream/*`), including the same
   constants (256 KiB blocks, 256 KiB burst / 64 KiB ceiling / 16 KiB
   quantum pacing, 65 kbps watchdog threshold with 2×1 s windows, 10/60 s
   auth rate limit) and the same disk formats — the SQLite store schema,
   WAL pragmas, `.dat`/`.idx` cache files, and `.bundle.json` Merkle
   manifest are byte/format compatible, so both servers can share a data
   directory.
3. **YouTube extraction** keeps the Node fast plane verbatim (ANDROID →
   IOS → VISIONOS → ANDROID_VR personas, identical payloads and headers)
   and replaces the resilient plane's cipher/parser worker clients with
   **innertube-rs 0.12.0** (embedded QuickJS via `rquickjs`): prefer
   `get_music_streaming_data` (YTMUSIC, `container: "webm"` → Opus itag
   251) with a `get_video_info` (AAC itag 140) fallback.
   **rustypipe-botguard 0.1.2** is feature-gated (`--features botguard`)
   to x86_64 Linux builds because deno_core's V8 has no
   aarch64-linux-android prebuilds; without it the resolver proceeds
   without PO tokens exactly like the Node server does when its attest
   worker fails. `rquickjs-sys` can be unified onto the `bindgen` feature
   with `--features quickjs-bindgen`.
4. **Verification.** The existing contract suite is used as the black-box
   acceptance gate: CI starts the Rust binary and runs
   `server/test/contract/api-contract.test.js` against it
   (`.github/workflows/ci-server-rs.yml`). Unit tests cover cache,
   coalescer, admission, pacer, range parsing, allowlist, and the bundle
   gate (WASM magic, Merkle roundtrip + tamper, Ed25519 signature
   tampered-payload/corrupted-signature cases, zip-slip). CI additionally
   builds x86_64-unknown-linux-gnu, aarch64-linux-android (via cross),
   and x86_64 + botguard.

## Consequences

**Positive**

- The relay now cross-compiles to Termux/Android as a single binary with
  a rustls-only TLS stack; `server/` keeps serving as the reference
  implementation and the escape hatch.
- The "zero media bytes in the managed heap" S21 rule is now enforced by
  construction for the Rust path: media flows through `Bytes` and
  positional file IO only.
- Shared on-disk state means an operator can run either implementation
  against the same data dir without migration.
- The contract suite gains a second, independent implementation as a
  consumer — a cheap differential-testing oracle.

**Negative / accepted costs**

- The SABR/UMP byte-streaming lane (Node `googlevideo` `SabrStream`) is
  **not** ported: descriptors with `is_sabr` (no progressive URLs
  anywhere) return 502 with a clear message. Every contract-observable
  path resolves progressive URLs on the fast or innertube planes;
  porting the UMP protocol over HTTP/2 is the main follow-up work item.
- Telemetry parity is honest-but-subset in places: `eventLoopLagMs` is
  tokio task-dispatch lag (10 ms ticker), memory reports real RSS with
  V8 heap fields zeroed, the tier governor is a monitored subset, and
  `dnsCacheActive` is reported `false` (Node's DNS cache exists to avoid
  libuv threadpool contention; tokio resolves on the blocking pool, so
  the workaround is unnecessary rather than missing).
- Two implementations must now be changed together for any API surface
  change; the cost is bounded by the contract suite and the shared disk
  formats, but it is real. Until the Rust port is declared canonical,
  `server/` wins any divergence.
- The `/api/stream` contract subtests are egress-gated on datacenter IPs:
  YouTube's bot check 502s the resolve path for BOTH the Node and Rust
  relays identically (same "Sign in to confirm you're not a bot"), so CI
  compares the two servers side by side (differential parity) instead of
  requiring absolute 21/21 from a datacenter runner.

**Follow-up work**

1. SABR/UMP streaming lane for full `is_sabr` parity.
2. Wire `verifyManifestSignature` into the live bundle-update path when
   releases ship signed manifests (same follow-up the Node server has).
3. Promote the tier governor from telemetry subset to the full elastic
   state machine if the Rust port becomes canonical.

## Compliance

- CI (`.github/workflows/ci-server-rs.yml`) runs on every PR touching
  `server-rs/**`: `cargo clippy`, `cargo test`, release builds for both
  targets, the botguard feature build, and the contract suite executed as a
  **differential parity gate** — against the running Rust relay AND the Node
  reference server in the same environment, failing only when the Rust
  relay fails a test the reference passes. (YouTube's datacenter-IP bot
  gate blocks `/api/stream` resolution on BOTH implementations
  identically — verified side by side — so upstream-gated subtests are
  environment-equal by construction; on non-gated egress both must pass.)
- `server/` and `core/` are untouched by this change; the diff is purely
  additive plus the docs/CI updates required by the documentation
  contract.
