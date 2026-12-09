---
id: S10
title: Local persistence
tier: client
status: active
owner: data
sources: [core/data/]
tests: [core/data/src/jvmTest/]
---

# S10 — Local persistence

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Room database, DAOs, migrations, offline-first library/queue/playlist state and generated schemas.

## Does not own

- Remote truth (S22) and conflict policy (S11).

## Current truth

- Local Room state is the source of truth; Supabase is the sync peer.
- `.backup` restore (`SettingsViewModel.android.kt` / `SettingsViewModel.jvm.kt`) stages incoming SQLite entries, verifies the 16-byte `SQLite format 3` header and minimum 100-byte size (`SqliteBackupValidation`), and deletes stale `-wal`, `-shm`, and `-journal` sidecars (`SqliteRestoreHelper`) before replacing the target database file (#463).
- Now Playing style default is the platform expect `defaultNowPlayingStyle()` carried in `core.patch` (#538 P2): Android (minSdk 26) falls back to `APPLE_MUSIC`, JVM/iOS to `SPOTIFY`; an explicit `NOW_PLAYING_STYLE` preference always wins. ComposeApp mirrors the expect to seed collector initials, so Android never flashes Spotify for a frame.

## Interfaces

- Repository interfaces (core/domain) → Room DAO → local state → S11 outbox.

## Decisions and specs

- Spec: [07_database_storage.md](../architecture/engines/07_database_storage.md)
- Decision: [ADR-003-hybrid-sqlite-supabase-sync](../adr/ADR-003-hybrid-sqlite-supabase-sync.md)

## Known limits / debt

- `runBlocking` DataStore reads on service/main threads were flagged in the Phase-1 audit.

## Refinement backlog

- Replace blocking reads with cached settings snapshots.

<!-- doc-verified-against: 94c15e975535394c0ccae8409b803adb6d9e05a5 -->
