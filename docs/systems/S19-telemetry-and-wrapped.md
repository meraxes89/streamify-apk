---
id: S19
title: Telemetry & Wrapped
tier: feature
status: active
owner: telemetry
sources: [streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/SupabaseWrappedSync.kt, composeApp/src/commonMain/kotlin/com/streamify/wrapped/, composeApp/src/commonMain/kotlin/com/streamify/wrapped/audio/, composeApp/src/commonMain/kotlin/com/streamify/wrapped/external/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/wrapped/]
tests: [composeApp/src/commonTest/kotlin/com/streamify/supabase/DeviceFleetTelemetryTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/WrappedCompilerTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/audio/WrappedSoundtrackEngineTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/WrappedSeasonGateTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/external/WrappedExternalHistoryPortTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/screen/home/wrapped/WrappedVisualsTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/screen/home/wrapped/WrappedScreenLayoutTest.kt, composeApp/src/commonTest/kotlin/com/streamify/analytics/PendingPlaybackWalStoreTest.kt]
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
- Adaptive UI (`WrappedScreen.kt`): Compact/Medium (`< 840.dp`) renders the `HorizontalPager` story reel inside a centered `widthIn(max = 560.dp)` scrollable column with `WrappedBackdrop`, `WrappedChapterRail`, `WrappedSoundtrackButton`, `awaitEachGesture` hold-to-pause + 30%/70% tap zones, `10_000 ms` auto-advance (4x slower when scrolled), `LocalWrappedStage` (`220..440.dp`), and `180 ms`-debounced soundtrack crossfading; Expanded (`>= 840.dp`) renders a centered `widthIn(max = 1200.dp)` `GridCells.Adaptive(400.dp)` report without dead footer padding or `560.dp` clipping, with 15s excerpt cycling and `Esc`/`M`/`S` shortcuts. `WrappedNotEnoughDataScreen` clamps content to `widthIn(max = 520.dp)` on large screens.
- Optional Tier 2 external history enrichment (`WrappedExternalHistoryPort`): `LastFmWrappedHistoryAdapter` (bounded to target year, `200`/page, max 15 pages, `300 ms` pacing) and `YouTubeMusicWrappedHistoryAdapter` feed `WrappedCompiler` asynchronously after Tier 1 hydration via `CompositeExternalHistoryProvider`.
- Metrolist-style Wrapped visual engine and chapters (`WrappedVisuals.kt`, `WrappedChapters.kt`, `wrapped_flex.ttf`, `WrappedStatusBarAppearance` expect/actual): provides alternating chapter palettes (`resolveWrappedPalette`), 3-pool drifting `WrappedBackdrop`, 7 animated `WrappedPattern`s, `FontVariation.Settings` spring `WrappedHeadline`, `WrappedMorphShape` / `WrappedShapedArtwork`, `WrappedRankBadge`, `WrappedRecordSleeve`, `WrappedMix` 4-column collage, 12-month `WrappedStreak` dot matrix (`playsByDay`, `streakStartDate`..`streakEndDate`), `WrappedHours` animated chart, `WrappedBiggestDay` tilted tear-off calendar, `WrappedListeningType` (`averageReleaseYear` listening age + archetype), `WrappedDecadesPoster`, and `WrappedSummary` trio + share/save actions, plus a spinning `MaterialShapes.SoftBurst` badge on Dec 3–31 `WrappedHomeCard`.

## Interfaces

- Playback events → `MonthlyTelemetryLedger` ∪ `PlaneBEventClient` → `WrappedCompiler` (`WrappedSnapshot`) → `WrappedViewModel` → cards + `WrappedSoundtrackEngine`.

## Decisions and specs

- Spec: [10_telemetry_profiler.md](../architecture/engines/10_telemetry_profiler.md)

## Known limits / debt

- Legacy `core/data/DatabaseDao.kt` still carries `LIMIT 100` on raw Room analytics queries; `WrappedCompiler` bypasses this via `MonthlyTelemetryLedger` + keyset-paginated Supabase history without touching `core/`.

## Refinement backlog

- All 4 Wrapped 2026 overhaul phases shipped on `feat/wrapped-2026-overhaul`.

<!-- doc-verified-against: 47d6b0a883ac0d8418dbfc72c5ff24b7b9a3e0ae -->
