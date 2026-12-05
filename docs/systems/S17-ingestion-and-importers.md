---
id: S17
title: Ingestion & importers
tier: feature
status: active
owner: ingestion
sources: [core/service/spotify/, core/data/src/commonMain/kotlin/com/maxrave/data/lastfm/, core/service/discord/, core/service/kizzy/, core/service/listenTogether/, composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/scraper/]
tests: []
---

# S17 — Ingestion & importers

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Importing catalogs and listening history from external services into the local library.

## Does not own

- Catalog mapping (S13), auth (S18), sync (S11).

## Current truth

- All importers are Kotlin service modules in the `core` submodule.
- Spotify link import in `composeApp` mints an anonymous web-player session (TOTP-derived, no user cookie or login) and pages the web player's pathfinder `fetchPlaylist` query, so public playlists import past the 100-track embed cap. The embed stays as the fallback and for album/track links; it is flagged partial when it fills its 100-entry page. See [ADR-021](../adr/ADR-021-anonymous-spotify-playlist-import.md).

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

<!-- doc-verified-against: e734962c242fd7e6b7c2178799d7c2b7bf264649 -->
