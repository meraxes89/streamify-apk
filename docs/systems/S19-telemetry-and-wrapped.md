---
id: S19
title: Telemetry & Wrapped
tier: feature
status: active
owner: telemetry
sources: [streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/SupabaseWrappedSync.kt, composeApp/src/commonMain/kotlin/com/streamify/wrapped/, composeApp/src/commonMain/kotlin/com/streamify/wrapped/audio/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/wrapped/]
tests: [composeApp/src/commonTest/kotlin/com/streamify/supabase/DeviceFleetTelemetryTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/WrappedCompilerTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/audio/WrappedSoundtrackEngineTest.kt]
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

## Interfaces

- Playback events → `MonthlyTelemetryLedger` ∪ `PlaneBEventClient` → `WrappedCompiler` (`WrappedSnapshot`) → `WrappedViewModel` → cards + `WrappedSoundtrackEngine`.

## Decisions and specs

- Spec: [10_telemetry_profiler.md](../architecture/engines/10_telemetry_profiler.md)

## Known limits / debt

- Legacy `core/data/DatabaseDao.kt` still carries `LIMIT 100` on raw Room analytics queries; `WrappedCompiler` bypasses this via `MonthlyTelemetryLedger` + keyset-paginated Supabase history without touching `core/`.

## Refinement backlog

- Phase 3: Adaptive Desktop `LazyVerticalGrid`, seasonal `LocalSlot("home.seasonal_wrapped")`, and GPU-safe expressive backdrops.
- Phase 4: Optional YouTube Music & Last.fm external history adapters.

<!-- doc-verified-against: c74048e26f4a6640e9fc2b9319ba122eda79669f -->
