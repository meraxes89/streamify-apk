<p align="center">
  <img src="composeApp/icon/circle_app_icon.png" alt="Streamify" width="100" />
</p>

<h1 align="center">Streamify</h1>
<h3 align="center">The free, open-source, cross-platform music streaming client.</h3>

<div align="center">

<img src="asset/screenshot/desktop/desktop-home.png" alt="Streamify on desktop: navigation rail, quick picks and trending playlists" width="100%" />

<p align="center">
  <a href="https://github.com/meraxes89/streamify-apk/releases"><img src="https://img.shields.io/github/downloads/meraxes89/streamify-apk/total?style=flat&logo=github&logoColor=F8F8F8&label=Downloads&labelColor=212123&color=0568FD" alt="Total Downloads" /></a>
  <a href="https://github.com/meraxes89/streamify-apk/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/meraxes89/streamify-apk/ci.yml?style=flat&logo=githubactions&logoColor=F8F8F8&label=Build&labelColor=000000" alt="Build Status" /></a>
  <a href="https://github.com/meraxes89/streamify-apk/releases/latest"><img src="https://img.shields.io/github/v/release/meraxes89/streamify-apk?style=flat&logo=semver&logoColor=F8F8F8&label=Release&labelColor=212123&color=0568FD" alt="Latest Release" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/meraxes89/streamify-apk?style=flat&label=License&labelColor=212123&color=0568FD" alt="License: AGPL-3.0-or-later" /></a>
</p>

<p align="center">
  <a href="https://www.star-history.com/meraxes89/streamify-apk"><img src="https://api.star-history.com/badge?repo=meraxes89/streamify-apk&type=rank" alt="Star History Rank" height="62" /></a>
</p>

</div>

> [!IMPORTANT]
> **Official builds come only from [GitHub Releases](https://github.com/meraxes89/streamify-apk/releases).** Releases are published through the unified CI pipeline, with a `SHA256SUMS` file in every release for verifying downloads. The Liquid Glass theme described below is a beta feature.

## About

Streamify is a free music streaming client built with Kotlin Compose
Multiplatform. It plays YouTube Music catalogs, renders synchronized lyrics,
and keeps a local-first library that syncs to Supabase. The project descends
from SimpMusic; the shared data/domain modules arrive through the `core` git
submodule (`maxrave-dev/core`) with the ordered local patch series in
`patches/core/` applied on top (see [`patches/core/README.md`](patches/core/README.md)).

Audio processing is Kotlin on Android (the Media3 `AudioProcessor` chain)
and ffmpeg filters through libmpv on Desktop; there is no native DSP core in
the shipped app ([ADR-009](docs/adr/ADR-009-kotlin-only-audio-pipeline.md)).

## Highlights

- **Liquid Glass (BETA).** The same Compose Multiplatform UI reflows from a
  1440 x 900 desktop canvas down to a 390 x 844 phone: an adaptive navigation
  rail, a floating mini-player pill, and a frosted-glass treatment wherever
  panels dock over content. Enable it under
  `Settings > Appearance > Enable liquid glass (BETA)` (or set
  `localStorage.enableLiquidGlass = "true"` on the wasm shell) and the
  translucent glass surfaces pick up the artwork and feed behind them.
- **YouTube Music playback.** Browse and play YouTube Music catalogs in the
  shared Compose UI, with background/media-session playback on Android.
- **Synchronized lyrics.** Synced lyrics rendered in the player across the
  phone, desktop, and wasm shells.
- **Local-first library.** Room SQLite on device, with optional sync to
  Supabase Postgres (LWW upserts, RLS, RPC) for libraries shared across
  devices.
- **Platform audio pipelines.** Android uses the Kotlin Media3
  `AudioProcessor` chain; Desktop uses libmpv via JNA with ffmpeg filter
  graphs. No native DSP core ships in the app (ADR-009).
- **One UI, every shell.** One Compose Multiplatform codebase (`composeApp`)
  runs on Android (`androidApp`, plus the `vivoAndroidApp` store variant),
  desktop (`desktopApp`), and in the browser as a wasmJs shell.
- **Desktop installers.** Windows, macOS, and Linux builds are packaged with
  Conveyor (`.msi`, `.dmg`, `.deb`/`.rpm`) and published to GitHub Releases.
- **Android integration.** Home-screen widgets, a media-session service, and
  ABI-split release APKs from the Android shell.

## Download

Official builds are published through the unified CI pipeline under
[GitHub Releases](https://github.com/meraxes89/streamify-apk/releases).
Every release attaches its binaries plus a `SHA256SUMS` file; verify a
download against it before installing. The Liquid Glass theme is beta, so
[report](https://github.com/meraxes89/streamify-apk/issues) anything that
breaks.

**Platforms** (assets of the latest release, `v1.0.7` at the time of writing)

- **Android** - `Streamify-v<tag>.apk` for most phones. Vivo phones get the
  separate `Streamify-vivo-v<tag>.apk` variant from `vivoAndroidApp`.
- **Windows** - `Streamify-<tag>.msi` (x86_64).
- **macOS** - `Streamify-<tag>.dmg`, Intel and Apple silicon. The shipped
  build requires macOS 15 or newer.
- **Linux** - `streamify_<tag>_amd64.deb` and
  `streamify-<tag>-1.x86_64.rpm` (x86_64).
- **Web** - `Streamify-main-web-wasm.zip`, the wasmJs browser shell archive.

## Build from source

Prerequisites: JDK 21, Android SDK with compileSdk 37, git. The Gradle wrapper
(9.8.1) fetches itself.

```bash
git clone --recursive https://github.com/meraxes89/streamify-apk.git
cd streamify-apk
for p in patches/core/*.patch; do git -C core apply --ignore-space-change --ignore-whitespace "../$p"; done  # same series CI applies
./gradlew :androidApp:assembleDebug
# androidApp/build/outputs/apk/debug/androidApp-debug.apk
```

Audio playback runs on the Kotlin Media3 `AudioProcessor` pipeline on Android
and `libmpv` via JNA on Desktop.

Other targets:

```bash
./gradlew :androidApp:testDebugUnitTest                                  # JVM tests
./gradlew :desktopApp:packageDistributionForCurrentOS                   # desktop installers
cd server && npm ci && npm start                                         # relay on :3000
```

## How to Contribute

> [!IMPORTANT]
> The best way to contribute is to grab a build from the
> [Releases](https://github.com/meraxes89/streamify-apk/releases) page and
> use it: find where it breaks, and say where it could be better.
>
> Ready to write code? [CONTRIBUTING.md](CONTRIBUTING.md) covers the
> workflow, tests, and review rules, and the
> [23-subsystem index](docs/SYSTEMS.md) is the place to start exploring.
> Security issues are not issues: report them privately per
> [SECURITY.md](SECURITY.md). See also the [Code of Conduct](CODE_OF_CONDUCT.md).

## UI showcase — Liquid Glass (BETA)

The same Compose Multiplatform UI reflows from a 1440 × 900 desktop canvas
down to a 390 × 844 phone: an adaptive navigation rail, a floating
**Liquid Glass (BETA)** mini-player pill, and the frosted-glass treatment
wherever panels dock over content. Enable it under
`Settings → Appearance → Enable liquid glass (BETA)`
(or set `localStorage.enableLiquidGlass = "true"` on the wasm shell) and the
translucent glass surfaces pick up the artwork and feed behind them.

<table>
  <tr>
    <td width="50%" align="center"><em>Desktop — Home / Discover</em></td>
    <td width="50%" align="center"><em>Desktop — Now Playing</em></td>
  </tr>
  <tr>
    <td width="50%"><a href="asset/screenshot/desktop/desktop-home.png"><img src="asset/screenshot/desktop/desktop-home.png" alt="Streamify on desktop: navigation rail, quick picks and trending community playlists under the Liquid Glass theme" title="Home / Discover"></a></td>
    <td width="50%"><a href="asset/screenshot/desktop/desktop-player.png"><img src="asset/screenshot/desktop/desktop-player.png" alt="Streamify on desktop: Now Playing split view with artwork, lyrics and the frosted glass mini-player pill" title="Now Playing"></a></td>
  </tr>
</table>

<p align="center">
  <a href="asset/screenshot/desktop/desktop-library.png"><img src="asset/screenshot/desktop/desktop-library.png" alt="Streamify on desktop: Library view with favorites, playback stats and synced playlists" title="Library" width="80%"></a><br>
  <em>Desktop — Library</em>
</p>

<table>
  <tr>
    <td width="33%" align="center"><em>Mobile — Home</em></td>
    <td width="33%" align="center"><em>Mobile — Now Playing</em></td>
    <td width="33%" align="center"><em>Mobile — Search</em></td>
  </tr>
  <tr>
    <td width="33%" align="center"><a href="asset/screenshot/mobile/mobile-home.png"><img src="asset/screenshot/mobile/mobile-home.png" alt="Streamify on a 390 × 844 phone: home feed with quick picks and trending playlists" title="Home"></a></td>
    <td width="33%" align="center"><a href="asset/screenshot/mobile/mobile-player.png"><img src="asset/screenshot/mobile/mobile-player.png" alt="Streamify on a phone: full-screen Now Playing view with artwork and synced lyrics" title="Now Playing"></a></td>
    <td width="33%" align="center"><a href="asset/screenshot/mobile/mobile-search.png"><img src="asset/screenshot/mobile/mobile-search.png" alt="Streamify on a phone: search results with the docked mini-player pill" title="Search"></a></td>
  </tr>
</table>

<sub>Captured against the live wasmJs shell with Liquid Glass (BETA) enabled; viewports 1440 × 900 (desktop) and 390 × 844 (mobile). The phone bottom bar in the wasm demo keeps its flat variant — the folding glass bar ships on the Android/iOS/desktop shells.</sub>

## Architecture

```
Platform shells                 androidApp, vivoAndroidApp, desktopApp,
                                composeApp (wasmJs browser, iOS framework)
        │ Koin DI, shared settings snapshots (immutable values)
        ▼
Playback + DSP                  Android: Media3 AudioProcessor chain (Kotlin)
                                Desktop: libmpv via JNA + ffmpeg af graphs
        │ PCM16 (8D also accepts PCM_FLOAT) / platform audio device
        ▼
Platform audio output           AudioTrack / mpv audio output / cast
Side planes: Room SQLite (WAL) <-> Supabase Postgres (LWW, RLS, RPC)
             server/ Fastify modular monolith (6 slices) + web bundle gate
```

> **HISTORICAL:** the `rust/` workspace and `native/` C++20 DSP layer were
> removed (commit `50b937f7`; [ADR-009](docs/adr/ADR-009-kotlin-only-audio-pipeline.md)).
> Older prose in `docs/architecture/ARCHITECTURE.md` and engine spec 02
> describes them as lineage, not current state.

## Repository layout

| Directory | Contents |
|---|---|
| [androidApp/](androidApp/README.md) | Android shell: manifest, Media3 services, widgets, release signing, vivo store variant |
| [composeApp/](composeApp/README.md) | Compose Multiplatform UI, ViewModels, navigation, Koin graph, sync engine |
| [streamify-modules/](streamify-modules/README.md) | Downstream extension suite (Koin IoC, media HAL, lyrics, Supabase, ffmpeg shim) |
| [desktopApp/](desktopApp/README.md) | Compose Desktop entry point, Conveyor packaging, memory tuning |
| [server-rs/](server-rs/README.md) | Rust tokio + axum relay, stream gateway, content-addressed WASM bundle delivery |
| [supabase/](supabase/README.md) | Postgres schema, RLS policies, realtime publications, LWW upserts |
| [scripts/](scripts/README.md) | CI harnesses, ABI parity gates, golden-vector generators, doc verification |
| [docs/](docs/README.md) | Architecture map, ADRs, playbooks, archive |
| core/ (submodule) | Upstream `maxrave-dev/core`: Room database, repositories, media3 service |

## Documentation index

- [Subsystem index](docs/SYSTEMS.md) — **start here**: S01–S23 with owner, boundaries and links
- [Documentation contract](docs/README.md) — four doc types, decision table, drift protocol
- [System architecture map](docs/architecture/ARCHITECTURE.md) — master layer map (contains historical native-core notes)
- [Architecture Decision Records](docs/adr/README.md) — ADR-001 through ADR-009
- [RFC index](docs/rfc/README.md) — proposals, accepted or rejected
- [Idea log](docs/IDEA_LOG.md) — append-only intake for daily ideas
- [Subsystem deep-dives](docs/architecture/engines/) — 13 engine documents (verify against the tree before trusting claims)
- [Developer playbooks](docs/playbooks/) — feature recipes, CI guide, codebase tour
- [Project philosophy](docs/PHILOSOPHY.md)
- [Hybrid sync architecture](supabase/HYBRID_SYNC_ARCHITECTURE.md)
- [Contributing](CONTRIBUTING.md), [Security policy](SECURITY.md), [Code of conduct](CODE_OF_CONDUCT.md)

## Star History

<a href="https://www.star-history.com/?repos=meraxes89%2Fstreamify-apk&type=date&releases=&legend=bottom-right">
 <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=meraxes89/streamify-apk&type=date&legend=bottom-right" />
</a>

## Contributors

<a href="https://github.com/meraxes89/streamify-apk/graphs/contributors">
  <img alt="Contributors" src="https://contrib.rocks/image?repo=meraxes89/streamify-apk">
</a>

## Licence

Streamify is free software under the [GNU Affero General Public License, version 3 or later (AGPL-3.0-or-later)](LICENSE).

---
<!-- doc-verified-against: 61e2a9902b91919f752fdaa67d10a1f078551ae9 -->
