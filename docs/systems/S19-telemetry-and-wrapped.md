---
id: S19
title: Telemetry & Wrapped
tier: feature
status: active
owner: telemetry
sources: [streamify-modules/supabase/src/commonMain/kotlin/com/streamify/supabase/SupabaseWrappedSync.kt, composeApp/src/commonMain/kotlin/com/streamify/wrapped/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/ui/screen/home/wrapped/]
tests: [composeApp/src/commonTest/kotlin/com/streamify/supabase/DeviceFleetTelemetryTest.kt, composeApp/src/commonTest/kotlin/com/streamify/wrapped/WrappedCompilerTest.kt]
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

## Interfaces

- Playback events → `MonthlyTelemetryLedger` ∪ `PlaneBEventClient` → `WrappedCompiler` (`WrappedSnapshot`) → `WrappedViewModel` → cards.

## Decisions and specs

- Spec: [10_telemetry_profiler.md](../architecture/engines/10_telemetry_profiler.md)

## Known limits / debt

- Legacy `core/data/DatabaseDao.kt` still carries `LIMIT 100` on raw Room analytics queries; `WrappedCompiler` bypasses this via `MonthlyTelemetryLedger` + keyset-paginated Supabase history without touching `core/`.

## Refinement backlog

- Phase 2: Isolated `WrappedSoundtrackEngine` (32 MiB volatile cache).
- Phase 3: Adaptive Desktop `LazyVerticalGrid`, seasonal `LocalSlot("home.seasonal_wrapped")`, and GPU-safe expressive backdrops.
- Phase 4: Optional YouTube Music & Last.fm external history adapters.

<!-- doc-verified-against: dd58e0b3b60e16bed71200d58c9b204431562349 -->
