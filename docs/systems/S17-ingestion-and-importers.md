---
id: S17
title: Ingestion & importers
tier: feature
status: active
owner: ingestion
sources: [core/service/spotify/, core/data/src/commonMain/kotlin/com/maxrave/data/lastfm/, core/service/discord/, core/service/kizzy/, core/service/listenTogether/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/scraper/]
tests: [composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/scraper/spotify/SpotifyPlaylistClientTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/scraper/PlaylistImportManagerTest.kt, composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/scraper/PlaylistImportResilienceTest.kt, streamify-modules/amazon-catalog/src/commonTest/kotlin/com/streamify/amazon/catalog/AmazonCatalogResilienceTest.kt, streamify-modules/amazon-catalog/src/commonTest/]
---

# S17 — Ingestion & importers

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Importing catalogs and listening history from external services into the local library.

## Does not own

- Catalog mapping (S13), auth (S18), sync (S11).

## Current truth

- All importers are Kotlin service modules in the `core` submodule.
- Spotify link import in `composeApp` uses an embed-first + Pathfinder v2 strategy (`SpotifyAnonymousPlaylistClient`): it fetches `open.spotify.com/embed/playlist/{id}` once for metadata, the first up-to-100 tracks, and the embed session's anonymous `accessToken` (returning in 1 request for <= 100 tracks), then exchanges a cached `clienttoken` and pages Pathfinder v2 `fetchPlaylistContents` (`limit = 50`) from `offset = 100` onward, falling back to the TOTP-minted Pathfinder v1 `fetchPlaylist` path if the embed token is missing or v2 fails before advancing. `PlaylistImportManager` resolves scraped tracks onto YouTube Music with `RESOLVE_CONCURRENCY = 4`, per-import query deduplication, and ±5s duration preference without artificial per-track delays. See [ADR-022](../adr/ADR-022-embed-first-spotify-playlist-import.md) (superseding [ADR-021](../adr/ADR-021-anonymous-spotify-playlist-import.md)).

## Interfaces

- External API → importer → local DAO/outbox.
- Playlist link → `ExternalPlaylistScraper` → `PlaylistImportManager` → local playlist DAO. Spotify playlists go through `SpotifyPlaylistGateway`; the web build goes through the server's `/api/playlist/scrape`, which is embed-only.

## Decisions and specs

- Spec: [08_ingestion_scraper.md](../architecture/engines/08_ingestion_scraper.md)

## Known limits / debt

- Rate-limit and retry behaviour is per-importer.
- Spotify pathfinder access is undocumented: the TOTP secret version and the persisted-query hash rotate, and there is no runtime hash discovery yet.
- The web build stays capped at 100 tracks because the Rust server scraper only reads the embed.

## Refinement backlog

- Document each importer's credential requirements in one table.
- Discover the Spotify persisted-query hash from the web-player bundle instead of pinning constants.

<!-- doc-verified-against: ce77bd5bde2afdb8a9aa196149e20efeac868777 -->
