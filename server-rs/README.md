# server-rs/ — 1:1 Rust port of the Streamify relay

A tokio + axum port of the Fastify 5 relay in `../server` ("streamify-relay"
v3.0.0). Same endpoints, same wire shapes, same four-layer stream data
plane — validated in CI against the **unmodified** Node contract suite
(`../server/test/contract/api-contract.test.js`) as a black-box
replacement. See [ADR-016](../docs/adr/ADR-016-rust-server-port.md) for
the decision record.

## Module map (diff against `../server/src`)

| Node | Rust | Notes |
|---|---|---|
| `app.js` | `src/state.rs` + `src/routes.rs` | slice wiring, router, CORS, auth hook |
| `bin/streamify-server.mjs` | `src/main.rs` | boot, tunnel, bundle updater, graceful shutdown |
| `slices/auth/routes.js` | `src/auth.rs` | constant-time PIN, 10/60 s per-IP rate limit, `HttpOnly; SameSite=Strict` cookie, Bearer + `x-room-pin` |
| `slices/catalog/*` | `src/catalog/` | innertube-rs client, mappers, SWR + pre-serialized JSON caching, top-1 suggestion pre-warm, Spotify/Apple playlist scraper |
| `slices/lyrics/*` | `src/lyrics/` | LRCLIB + tokenless YTM ATV timed-lyrics lane |
| `slices/thumb/*` | `src/thumb.rs` | SSRF allowlist (4 domains), loopback/private blocking, `redirect: error` |
| `slices/stream/*` | `src/stream/` | resolver + store + the L1–L4 pipeline (below) |
| `slices/room/*` | `src/rooms/` | axum-WS room sync, EBML Opus extractor, 4-timestamp clock sync |
| `platform/bundle-gate.mjs` | `src/staticfiles/bundle_gate.rs` | WASM magic, Merkle root, atomic symlink, placeholder |
| `scripts/update-bundle.mjs` | `src/staticfiles/updater.rs` | GitHub Releases updater (SHA256SUMS, zip-slip, keep-3 GC, lockfile) |
| `platform/cloudflare-tunnel.mjs` | `src/tunnel.rs` | quick + named tunnels, auto-restart, binary discovery/download |
| `platform/tier/*`, `survival.js` | `src/tier.rs`, `src/survival.rs` | hardware probe → Micro/Balanced/Workstation, 1 Hz governor, oom_score_adj + PSI, Termux wake lock |
| `lib/cache.js`, `single-flight.js`, `range.js` | `src/lru.rs`, `src/range.rs` | LRU+TTL, shared single-flight futures, HTTP range parser |

## Run

```bash
cd server-rs
cargo run --release
# listens on 0.0.0.0:${STREAMIFY_PORT:-${PORT:-3000}}
# optional: ROOM_PIN / STREAMIFY_PIN protects /api/* behind POST /api/auth/join
```

Environment variables (all shared with the Node server):

| Variable | Meaning |
|---|---|
| `STREAMIFY_HOST` / `STREAMIFY_PORT` / `PORT` | bind address (default `0.0.0.0:3000`) |
| `ROOM_PIN` / `STREAMIFY_PIN` | enable PIN auth (cookie + Bearer + `x-room-pin`) |
| `STREAMIFY_PROFILE` | `low` / `balanced` / `high` / `auto` (sized from RAM; Termux ≤ 3.5 GB → low) |
| `STREAMIFY_DATA_DIR` | overrides the cache dir (default `$XDG_CACHE_HOME/streamify/server`) |
| `STREAMIFY_SERVER_DIR` | dir holding `bundles/`, `public/`, `pubkey.pem`, `.state/` (default: beside the binary) |
| `STREAMIFY_TUNNEL=1` / `CLOUDFLARE_TUNNEL_TOKEN` | Cloudflare quick/named tunnel (enables trustProxy) |
| `STREAMIFY_DISABLE_AUTO_UPDATE=1` | disable the background bundle updater |
| `STREAMIFY_LOG=1` | enable tracing logs |

CLI: `server-rs update-bundle [--force] [--tag <tag>]` runs the bundle
updater standalone (like `node scripts/update-bundle.mjs`).

## Endpoints

Identical to the Node server — see `../server/README.md` for the full
table: `/api/health`, `/api/capabilities` (26 strings),
`/api/tunnel`, `/api/yt/home|search|next|suggest|browse`,
`/api/yt/lyrics`, `/api/yt/thumb`, `GET+POST /api/playlist/scrape`,
`GET|HEAD /api/stream[/:videoId]`, `/api/stream/:videoId/manifest.mpd`,
`/api/stream/prefetch[/cancel|/status]`, `/api/room/list`,
`/api/room/:roomId`, `WS /api/room/:roomId/sync`, and the
content-addressed static delivery under `/`.

## The 4-layer stream pipeline

1. **L1 `SparseBlockCache`** — 256 KiB disk blocks; cache hits consume
   zero admission permits; `<= 256 KiB` ranges served via direct reads;
   segmented-LRU eviction with 85 %/70 % hysteresis.
2. **L2 `StreamCoalescer`** — single-flight dedup for cold misses;
   followers attach without permits; refcounted upstream abort.
3. **L3 `AsyncAdmission`** — priority-queued semaphore
   (playback > seek > segment > prefetch; global = profile max streams,
   per-IP 4) → 503 + `Retry-After` on saturation, 504 on timeout.
4. **L4 per-client streaming** — independent range readers, the
   token-bucket `pacer` (256 KiB burst, 16 KiB quanta, 100 ms shared
   wheel) and the `watchdog` (≤ 65 kbps over 2 windows → persona demote
   + resolved-URL eviction).

## YouTube extraction

**innertube-rs 0.12.0** with the `rquickjs-sys` `bindgen` feature:

* elite audio prefers YTMUSIC `get_music_streaming_data` with
  `container: "webm"` → **Opus itag 251** (48 kHz, ~140–160 kbps);
* fallback: WEB-player `get_video_info` → **itag 140 AAC** via
  `get_streaming_data`;
* the resolver caches descriptors in the LRU + SQLite store with
  `expire`-param expiry parsing.

## Features

```toml
[features]
default = []
botguard = ["dep:rustypipe-botguard"]
```

`botguard` gates `rustypipe-botguard 0.1.2` (PO-token attestation via
v8). It only builds where v8 prebuilts exist (x86_64 Linux); **keep it
off for aarch64-linux-android/Termux** — CI checks it separately.

## Build targets

```bash
cargo build --release                                   # x86_64-unknown-linux-gnu
cargo check --features botguard                         # x86_64 with attestation
cargo ndk --target arm64-v8a --platform 24 build --release \
  --no-default-features                                  # aarch64-linux-android (Termux)
```

The whole tree is `openssl-sys`-free: reqwest uses
`rustls-tls-webpki-roots`, rusqlite bundles SQLite, and flate2 uses the
pure-Rust miniz backend, so the Android cross-build needs only the NDK.

## Tests

```bash
cargo test                    # unit + integration (mock upstream, no network)
```

CI additionally boots the release binary and runs the Node contract
suite against it:

```bash
cd ../server && npm ci
TEST_BASE_URL=http://127.0.0.1:3000 node --test test/contract/api-contract.test.js
```

## Known gaps vs Node (ADR-016)

* **SABR/UMP byte streaming** is not ported (the resolver always yields
  progressive itag-251/140 URLs; the DASH MPD generator is ported).
* **EBML stream parsing** uses a parse cursor — Node re-parses (and
  duplicates frames); the port yields each Opus frame once.
* Catalog `gl` uses the shared `IN` innertube session (the parameter is
  accepted and cache-keyed; per-region sessions are lazy).
* `verifyManifestSignature` is ported and unit-tested but not wired into
  the live bundle path — exactly like the Node server today.
