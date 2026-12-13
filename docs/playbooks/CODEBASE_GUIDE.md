# Streamify — Codebase Guide

> The folder-by-folder map of the codebase, generated from the live tree.
> Folder purposes are authored; the package/file counts are real. See each
> folder's own `README.md` for depth, [ARCHITECTURE.md](../architecture/ARCHITECTURE.md)
> for the system view, and [SYSTEMS.md](../SYSTEMS.md) for the S01–S27 index.

> **HISTORICAL note:** this guide previously mapped a monolithic
> `app/src/main/java/com/streamify/app/` module with native/Rust engines —
> that tree was retired (commit `50b937f7`, the multiplatform restructure,
> and the legacy archive). The current layout is Kotlin Multiplatform:
> `composeApp` + shells + `streamify-modules/` + the `core/` submodule +
> `server-rs/`.

## Top-level layout

| Folder | What it is |
|---|---|
| `composeApp/` | Compose Multiplatform UI module (namespace `com.maxrave.simpmusic`): screens, navigation, ViewModels, Koin graph — 956 Kotlin files across androidMain / commonMain / iosMain / jvmMain / wasmJsMain / commonTest / jvmTest |
| `androidApp/` | Thin Android shell (entry, manifest, signing) |
| `vivoAndroidApp/` | Vivo store variant shell |
| `desktopApp/` | Compose Desktop entry (`main()`, Conveyor installers) |
| `streamify-modules/` | The extension suite (see table below) |
| `core/` | Git submodule (`maxrave-dev/core`): upstream data/domain/media + service modules (see table below); patched via append-only `patches/core/` |
| `server-rs/` | Rust (tokio + axum) relay server replacing the retired Node `server/` |
| `supabase/` | Schema, migrations, SQL test suite, RLS |
| `tools/sdui-studio/` | SDUI Studio CLI (`:tools-sdui-studio`) |
| `docs/` | The authority: SYSTEMS.md, system pages, ADRs, RFCs, playbooks |
| `fixtures/` | Generated test fixtures (audio, acoustic embeddings, historical jam vectors) |
| `.github/workflows/` | CI: `ci.yml` hub + `_ci-*` spokes + companion lanes |
| `room-wasm-stub/`, `cast/`, `cast-empty/`, `lastfm/`, `lastfm-empty/`, `crashlytics/`, `crashlytics-empty/` | Small KMP stub/vendor modules wired from `settings.gradle.kts` |

## `streamify-modules/` (the extension suite)

| Module | Purpose |
|---|---|
| `media-hal/` | Audio output HAL abstraction (device routing, cast, spatial capability) — S09 |
| `lyrics-slyr/` | SLYR/LRC binary lyrics engine — S14 |
| `supabase/` | Supabase clients: auth, sync v5 (six-plane), Wrapped telemetry, admin RPCs — S11/S18/S19/S27 |
| `home-brain/` | On-device TasteCore/HomeBrain personalization — S16 |
| `navigation/` | KMP spatial motion, MotionResolver, StreamifyNavHost — S25 |
| `motion/` | Motion primitives shared with navigation |
| `notifications/` | Signed notification rendering |
| `sdui-contract/`, `sdui-core/`, `sdui-compose/` | SDUI platform: Ed25519 contract, runtime, CMP renderer — S26 |
| `search-core/` | Shared search core — S13 |
| `amazon-catalog/` | Amazon catalog ingestion |
| `streamify-graphics/` | Sovereign GPU engine (Skia/Metal shaders, DRS) — S24 |
| `ffmpeg-compat-shim/` | FFmpeg compatibility shim |

## `core/` submodule (upstream — never edited in place)

| Path | Purpose |
|---|---|
| `core/common/` | Shared upstream utilities |
| `core/data/` | Room database, DAOs, entities — S10 |
| `core/domain/` | Domain layer |
| `core/media/media3/`, `core/media/media3-ui/` | Media3 playback engine + audio processors — S06/S08 |
| `core/media/media-jvm/`, `core/media/media-jvm-ui/` | Desktop libmpv playback via JNA — S07 |
| `core/service/ktorExt/` | Ktor extensions |
| `core/service/kotlinYtmusicScraper/` | YouTube Music scraping — S12 |
| `core/service/spotify/`, `core/service/discord/`, `core/service/kizzy/` | Importers — S17 |
| `core/service/lyricsService/` | Lyrics service — S14 |
| `core/service/listenTogether/` | Metrolist-compatible WebSocket listen-together client + protocol — S15 (live surface; the Jam engine itself is removed) |
| `core/service/loginSync/` | Login sync — S18 |
| `core/service/autoEqService/`, `core/service/aiService/` | AutoEq curves, AI service |

## `composeApp/src/commonMain/kotlin/` package map

Under `com/maxrave/simpmusic/` (the shared KMP namespace):

| Package | Files | Purpose |
|---|---|---|
| `data/lyrics/` | 25 | Lyrics data providers |
| `data/bestpart/`, `data/discography/`, `data/search/`, `data/update/`, `data/scraper/` (+ `scraper/spotify/`) | 3/3/4/5/4 | Best-part, discography, search, self-update, external playlist import |
| `di/` | 2 | Koin modules (ViewModelModule, shared graph) |
| `expect/` (+ `expect/ui/`) | 8/25 | expect/actual platform surfaces |
| `extension/`, `pagination/`, `utils/`, `startup/` | 5/1/10/1 | Shared utilities |
| `ui/component/` (+ capture/lyrics/selection/taste) | 82+ | Shared component library |
| `ui/icon/` | 123 | Icons |
| `ui/navigation/` + destinations (home 13, library 3, list 8, login 4, player 1, search 1) + graph 5 | ~40 | Typed navigation graph |
| `ui/screen/` | 2 + home 14 (+ analytics 4, calibration 3, wrapped 6), library 5, login 6, other 15, player 7 (+ content 8, applemusic 10, expressive 2, soundcloud 1) | One folder per destination |
| `ui/theme/` | 10 | Design tokens |
| `viewModel/` (+ `viewModel/base/`) | 40+1 | Presentation state (SharedViewModel + feature VMs) |

Under `com/streamify/` (the extension namespace, mirrored from `streamify-modules`):

| Package | Files | Purpose |
|---|---|---|
| `analytics/` (+ `di/`) | 7+1 | Playback analytics engine |
| `announcements/` (+ `ui/`) | 13+2 | Popup governance — S20 |
| `brain/` (+ `adapter/`, `di/`) | 11+1 | HomeBrain host adapters — S16 |
| `notifications/` (+ `ui/`) | 3+1 | Notification UI |
| `sdui/` (+ `ui/`) | 8+2 | SDUI host adapters — S26 |
| `sync/` (+ `v5/` with planea–planef, di) | 7+26 | StreamifySyncEngine + sync v5 planes — S11 |
| `telemetry/` | 9 | Listening telemetry spine — S19 |
| `wrapped/` (+ `audio/`, `external/`) | 4+2+1 | Wrapped cards — S19 |

Source-set notes: `androidMain` hosts Android actuals; `jvmMain` has
`DesktopApp.kt` (`runDesktopApp`); `wasmJsMain` mounts the browser app on
`room-wasm-stub` shims; `iosMain` expect/actuals are kept but iOS targets
are currently commented out of the build. Tests live in `commonTest/`
(shared) and `jvmTest/` (what `_ci-desktop` runs).

## `server-rs/` (Rust relay — S21)

tokio + axum + reqwest (rustls) relay: room-style auth (`STREAMIFY_PIN`,
`/api/auth/join`, constant-time compare), catalog and lyrics and thumbnail
routes, 4-layer stream data plane, WebSocket room relay (`src/room/`),
content-addressed wasm bundle delivery. Black-box contract suite:
`server-rs/tests/contract/api-contract.test.js`. Built and tested by
`ci-server-rs.yml` (`cargo clippy`, `cargo test`, release builds for
x86_64 Linux and aarch64-android/Termux).

## `supabase/` (backend — S22)

`schema.sql` + `migrations/` (RLS, RPCs, publications), the SQL regression
suite in `sql/tests/` (`00`–`06` + `rls_test.sql`, run by `ci.yml` and
`sync-governance-s23.yml`), and `sql/jam_lease.sql` / `jam_rpc.sql`
retained as historical Jam artifacts. See
[supabase/README.md](../../supabase/README.md) and
[BACKEND_DB_SYNC.md](BACKEND_DB_SYNC.md).
