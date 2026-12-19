---
id: S10
title: Local persistence
tier: client
status: active
owner: data
sources: [core/data/]
tests: [core/data/src/jvmTest/, composeApp/src/jvmTest/kotlin/com/streamify/db/MusicDatabaseMigrationTest.kt]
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
- Now Playing style default is the platform expect `defaultNowPlayingStyle()` carried in `patches/core/0001-base-core.patch` (#538 P2; series adopted in #541 Phase 1): every target is pinned to `APPLE_MUSIC` (Android minSdk 26): the patched flow ignores the stored/synced `NOW_PLAYING_STYLE` value entirely, so no device or sync state can select another style. ComposeApp mirrors the expect to seed collector initials, so no platform ever flashes another style for a frame.
- `jio_saavn_enabled` DataStore preference (#541, `patches/core/0002-jiosaavn-stream-provider.patch`): String `"TRUE"/"FALSE"` following the house pattern, **default `TRUE`** — absent key means the JioSaavn provider attempts resolution (see S12 for the swap policy). `deleteAllNewFormats()` (`DatabaseDao`, `DELETE FROM new_format`) backs `StreamRepository.invalidateAllFormats()`, called when the preference flips so rows resolved under the previous provider stop serving.

## Interfaces

- Repository interfaces (core/domain) → Room DAO → local state → S11 outbox.

## Decisions and specs

- Spec: [07_database_storage.md](../architecture/engines/07_database_storage.md)
- Decision: [ADR-003-hybrid-sqlite-supabase-sync](../adr/ADR-003-hybrid-sqlite-supabase-sync.md)

## Known limits / debt

- `runBlocking` DataStore reads on service/main threads were flagged in the Phase-1 audit.
- Pagined/limited song queries are deterministic (#567, `patches/core/0015-deterministic-paging-order.patch`): `getDownloadedSongs`/`getDownloadingSongs` previously had no `ORDER BY`, so the 100-per-page read loop walked physical row order and a download completing mid-loop shifted offsets (duplicate/dropped rows); `getMostPlayedSongs`, `getLikedSongsByArtist`, `getAllSongs`, and the sibling limited queries (liked songs/thumbnails, canvas songs, liked albums/playlists) resolved ties physically, flipping top-50 membership after VACUUM/restore. All now order by their display key plus a primary-key tie-break matching the downstream ViewModel sorts. Covered by `DatabasePagingOrderTest`.
- Room v27 → v28 migration harness (`composeApp/src/jvmTest/kotlin/com/streamify/db/MusicDatabaseMigrationTest.kt`): verifies `MusicDatabase` schema upgrades via `BundledSQLiteDriver` on JVM (preserving `local_playlist` and `pair_song_local_playlist` rows and validating `sync_change` and `syncId` columns) ahead of the Room v29 collaborative playlist schema.
- Data-driven migration loop (`MusicDatabaseMigrationLoopTest`, S23 Trap 6): seeds every exported schema v13–v28 from its own `core/data/schemas/.../N.json` DDL (entities/indices/views/setupQueries, `${TABLE_NAME}` expanded), opens at v29 (with the 10 production `DatabaseModule` `onOpen` callback indexes pre-created on v28 to exercise `AutoMigration28_29`), asserts `user_version == 29`, unconditional probe-playlist preservation (INSERT built from each version's field metadata), and DAO answers. v1–v12 are a pinned gap: 5→6, 10→11, 12→13 use KMP `SQLiteConnection` `Migration` objects registered only in `androidMain` (`MusicDatabase.android.kt`), which the JVM builder cannot apply (Tier 1 instrumented coverage, S23).
- Runtime callback indexes vs schema validation (`patches/core/0041-room-callback-indices-migration.patch`): the `DatabaseModule` `onOpen` callback (patch `0001`) creates ten hot-column indexes no schema bundle declares; Room's exact-match post-migration validation rejected them on upgrade to v29 ("Migration didn't properly handle: song") because the automigration does not touch those tables. `AutoMigration28_29` drops the ten indexes in `onPostMigrate`; the callback recreates them on open. `MusicDatabaseMigrationTest.migrate28To29WithCallbackIndicesPreservesRows` seeds a v28 database carrying the callback indexes — when the database version next bumps, re-seed at the previous version the same way.

## Refinement backlog

- Replace blocking reads with cached settings snapshots.

<!-- doc-verified-against: eb8fad3e32f3f0785891cdc9cab31c4386bebde5 -->
