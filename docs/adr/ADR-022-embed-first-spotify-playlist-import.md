---
id: ADR-022
title: Embed-first Spotify playlist retrieval and concurrent track resolution
status: Accepted
date: 2026-12-08
verified: 449e6d11b87c56c0348bc4946eea46a854d5633b
---

# ADR-022: Embed-first Spotify playlist retrieval and concurrent track resolution

## Context

[ADR-021](ADR-021-anonymous-spotify-playlist-import.md) introduced an anonymous TOTP-minted
Pathfinder v1 `fetchPlaylist` flow to import public Spotify playlists past the 100-track embed cap.
In practice, two issues remained:

1. **TOTP / Pathfinder v1 fragility and cold-start overhead:** Every cold import required fetching
   a rotating TOTP cipher from an external GitHub repository (`spot-secrets-go`), calling
   `open.spotify.com/api/token`, calling `clienttoken.spotify.com/v1/clienttoken`, and then
   paging Pathfinder v1 `fetchPlaylist`. When TOTP secrets or `fetchPlaylist` hashes rotated or
   failed, the scraper fell back to the 100-track embed cap.
2. **Slow YouTube track resolution:** `PlaylistImportManager` resolved tracks onto YouTube Music
   with `Semaphore(3)`, an unconditional `delay(100)` inside every semaphore permit, no query
   deduplication for repeated tracks, and no duration matching across search candidates.

## Decision

Adopt Metrolist's **embed-first + Pathfinder v2 (`fetchPlaylistContents`)** scraping strategy in
`SpotifyAnonymousPlaylistClient`, while retaining TOTP Pathfinder v1 as a fallback when the embed
lacks an `accessToken` or Pathfinder v2 fails on the first continuation page:

1. **Single-request embed fetch:** `GET https://open.spotify.com/embed/playlist/{id}` and parse
   `<script id="__NEXT_DATA__">` (`parseSpotifyEmbedPage`). Extract playlist title, up to 100
   tracks, and `props.pageProps.state.settings.session.accessToken`.
2. **Fast path for <= 100 tracks:** Return immediately in one HTTP request with `isPartial = false`
   when `items.size < 100`.
3. **Pathfinder v2 continuation for 100+ tracks:** Exchange a cached `clienttoken` (14-day default
   TTL) via `POST https://clienttoken.spotify.com/v1/clienttoken`, then page
   `POST https://api-partner.spotify.com/pathfinder/v2/query` (`fetchPlaylistContents`,
   `limit = 50`) starting at `offset = 100`, handling `429` `Retry-After` (1–5s, up to 2 retries).
4. **TOTP v1 fallback:** If the embed omits `accessToken` or Pathfinder v2 fails before advancing
   past `offset = 100`, fall back to the TOTP-minted Pathfinder v1 `fetchPlaylist` flow from
   `offset = 100` (or `offset = 0` if the embed itself failed).
5. **Faster YouTube resolution:** Raise `PlaylistImportManager` concurrency to
   `RESOLVE_CONCURRENCY = 4`, remove the per-track `delay(100)` sleep, deduplicate identical
   `(query, durationSec)` searches within an import via a `Deferred` cache, synchronize
   `resolvedCount` with a `Mutex`, and prefer candidates within `±5s` of `track.durationSec`.

## Consequences

- Positive: Playlists of <= 100 tracks scrape in 1 HTTP request with zero external TOTP dependency.
- Positive: 100+ track playlists continue past 100 tracks using the embed's own anonymous
  `accessToken` + Pathfinder v2 `fetchPlaylistContents`, with TOTP v1 as a safety net.
- Positive: Track resolution removes artificial 100ms-per-track sleeps, increases concurrency to 4,
  and avoids duplicate YouTube searches.
- Negative: Embed tracks and Pathfinder v2 still rely on undocumented Spotify web-player schemas
  and a pinned `PLAYLIST_CONTENTS_HASH`.

## Compliance

- `SpotifyPlaylistClientTest` pins `parseSpotifyEmbedPage`, `parseSpotifyPlaylistPage` for
  `fetchPlaylistContents`, and `collectSpotifyPlaylist` seeded from `offset = 100`.
- `PlaylistImportManagerTest` pins `pickBestSongCandidate` duration matching and fallback.
- `S17` documents the updated behaviour; this ADR supersedes [ADR-021](ADR-021-anonymous-spotify-playlist-import.md).

---

<!-- doc-verified-against: 449e6d11b87c56c0348bc4946eea46a854d5633b -->
