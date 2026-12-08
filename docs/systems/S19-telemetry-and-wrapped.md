---
id: S19
title: Telemetry & Wrapped
tier: feature
status: active
owner: telemetry
sources: [streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/SupabaseWrappedSync.kt, composeApp/src/commonMain/kotlin/com/streamify/wrapped/, composeApp/src/commonMain/kotlin/com/streamify/wrapped/audio/, composeApp/src/commonMain/kotlin/com/streamify/wrapped/external/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/wrapped/]
tests: [composeApp/src/commonTest/kotlin/com/streamify/supabase/DeviceFleetTelemetryTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/WrappedCompilerTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/audio/WrappedSoundtrackEngineTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/WrappedSeasonGateTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/external/WrappedExternalHistoryPortTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/screen/home/wrapped/WrappedVisualsTest.kt]
---

# S19 — Telemetry & Wrapped

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Device fleet registration, listening-stat upload and the Wrapped summary UI.

## Does not own

- Playback events (S06), sync (S11), Supabase schema (S22).

## Current truth

- Wrapped cards are Compose code; the upload path lives in the Supabase module.
- `WrappedCompiler` (`composeApp/src/commonMain/kotlin/com/streamify/wrapped/WrappedCompiler.kt`) compiles an immutable `WrappedSnapshot` in `commonMain` by unioning lossless `MonthlyTelemetryLedger` shards with keyset-paginated `PlaneBEventClient.fetchListeningHistory` (`limit = 1000`), preserving legacy read-only SQLite stats without modifying `core/`.
- Progressive eligibility (`EMPTY`, `MINI`, `STANDARD`, `FULL`) unlocks Wrapped starting at `totalPlayCount >= 1`, with concurrent 15-album year backfill (`Semaphore(3)`) and a `0.35f` `DECADES` coverage floor.
- `WrappedCacheStore` persists versioned (`schemaVersion = 1`) cloud watermarks and album-year caches via `BrainSegmentWriter`, quarantining corrupt snapshots cleanly.
- `WrappedSoundtrackCoordinator` (`composeApp/src/commonMain/kotlin/com/streamify/wrapped/audio/WrappedSoundtrackCoordinator.kt`) runs chapter-synced audio through an isolated platform backend (dual `ExoPlayer` + 32 MiB `SimpleCache` in `cacheDir/wrapped_audio/` on Android) with zero `AnalyticsRepository` / `HomeBrain` / `SimpleMediaService` pollution, deterministic main-player pause/resume, and `ColdStartGate.INTERACTIVE_READY` orphan cache cleanup.
- Adaptive UI (`WrappedScreen.kt`): Compact (`< 840.dp`) renders the `HorizontalPager` story reel with `180 ms`-debounced `settledPage` soundtrack crossfading and `LiquidGlassIconButton` mute toggle; Expanded (`>= 840.dp`) renders a `LazyVerticalGrid` editorial report with 15s excerpt cycling and keyboard shortcuts (`Esc`, `M`, `S`). Includes `WrappedPatternsCard`, `WrappedArtistMixCard`, `DataCoverageDisclosure` footer on `WrappedShareCard`, and Dec 3–31 `WrappedHomeCard` wired to both native Home and SDUI `LocalSlot("home.seasonal_wrapped")`.
- Optional Tier 2 external history enrichment (`WrappedExternalHistoryPort`): `LastFmWrappedHistoryAdapter` (bounded to target year, `200`/page, max 15 pages, `300 ms` pacing) and `YouTubeMusicWrappedHistoryAdapter` feed `WrappedCompiler` asynchronously after Tier 1 hydration via `CompositeExternalHistoryProvider`.
- Phase 1 Metrolist-style Wrapped visual engine (`WrappedVisuals.kt`, `wrapped_flex.ttf`, `WrappedStatusBarAppearance` expect/actual): provides alternating chapter palettes (`resolveWrappedPalette`), 3-pool drifting `WrappedBackdrop`, 7 animated `WrappedPattern`s, `FontVariation.Settings` spring `WrappedHeadline`, `WrappedMorphShape` / `WrappedShapedArtwork`, `WrappedRankBadge`, `WrappedSticker`, `WrappedPills`, and `WrappedFigure` (not yet wired into `WrappedScreen.kt` until Phases 2–3).

## Interfaces

- Playback events → `MonthlyTelemetryLedger` ∪ `PlaneBEventClient` → `WrappedCompiler` (`WrappedSnapshot`) → `WrappedViewModel` → cards + `WrappedSoundtrackEngine`.

## Decisions and specs

- Spec: [10_telemetry_profiler.md](../architecture/engines/10_telemetry_profiler.md)

## Known limits / debt

- Legacy `core/data/DatabaseDao.kt` still carries `LIMIT 100` on raw Room analytics queries; `WrappedCompiler` bypasses this via `MonthlyTelemetryLedger` + keyset-paginated Supabase history without touching `core/`.

## Refinement backlog

- All 4 Wrapped 2026 overhaul phases shipped on `feat/wrapped-2026-overhaul`.

<!-- doc-verified-against: 0804ba417b0880a70525ccb4307f7e844a538160 -->
