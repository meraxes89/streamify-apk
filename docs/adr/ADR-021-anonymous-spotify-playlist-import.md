---
id: ADR-021
title: Anonymous Spotify web-player retrieval for link import
status: Accepted
date: 2026-12-05
verified: a37feb7ca7d4b11ebfe1916f74210aaea54f91bf
---

# ADR-021: Anonymous Spotify web-player retrieval for link import

## Context

Importing a Spotify playlist from a link must return the whole playlist. Today only the public
embed is read, and Spotify caps its `trackList` at 100 entries server-side. A 200-track playlist
imports as 100 tracks with no warning. The previous expansion tier called
`open.spotify.com/get_access_token` and then `api.spotify.com/v1/playlists/{id}`; Spotify closed
that path: the token endpoint no longer issues anonymous tokens, the public Web API playlist
endpoint requires OAuth, and since the February 2026 Web API changes non-owned playlists return
metadata without contents. The parser also still expected the pre-rename `tracks[].track` shape.

The product constraints are: a link in, the complete playlist out; no user cookies, no user
tokens, no Spotify login; no CSV or manual export.

## Decision

Mint Spotify's **anonymous web-player session** on-device and read the playlist through the web
player's own **pathfinder** GraphQL API (`fetchPlaylist`, offset-paged). Nothing is asked from the
user and nothing is persisted: the session lives in memory for the duration of an import.

It reuses the TOTP web-token and client-token primitives the app already uses for Spotify
search, lyrics and canvas, but mints the session without the user's `sp_dc` cookie. It is implemented
in `composeApp` (`data/scraper/spotify/SpotifyPlaylistClient.kt`) because the existing TOTP and
client-token primitives are reusable from `core/service/spotify` without changing the `core`
submodule.

### Specification

1. **TOTP secret.** Read the rotating secret dictionary (`spot-secrets` JSON, highest numeric
   version). Fall back to the pinned v61 cipher when the dictionary is unreachable. Generate the
   6-digit code with the existing `SpotifyTotp` (30-second step).
2. **Anonymous access token.** `GET https://open.spotify.com/api/token` with
   `reason=init`, `productType=web-player`, `totp`, `totpServer`, `totpVer`, a browser
   `User-Agent`, and **no Cookie header**. The response is
   `{ clientId, accessToken, accessTokenExpirationTimestampMs, isAnonymous: true }`.
3. **Client token.** `POST https://clienttoken.spotify.com/v1/clienttoken` through the existing
   `SpotifyClient.getSpotifyClientToken()`. Cache it with the access token.
4. **Playlist query.** `POST https://api-partner.spotify.com/pathfinder/v1/query` with
   `Authorization: Bearer <accessToken>`, `Client-Token`, `App-Platform: WebPlayer`, and a
   persisted-query body:
   `fetchPlaylist` with variables
   `{ uri: "spotify:playlist:<id>", offset, limit, enableWatchFeedEntrypoint: false }`.
   Try the current bundle hash first and the previous hash as a rotation fallback.
5. **Pagination.** Page size 100. Advance `offset` by the number of returned content items
   (including skipped episodes/local files), stop when the reported `totalCount` is reached, a
   page is empty, or the 5000-track safety cap is hit. Preserve playlist order, including
   repeated tracks.
6. **Mapping.** `data.playlistV2.content.items[].itemV2.data`; keep entries with
   `__typename == "Track"`; title `name`, artists `artists.items[].profile.name`,
   duration `trackDuration.totalMilliseconds`, identity `uri`. Skip anything else.
7. **Expiry.** Treat `accessTokenExpirationTimestampMs` as authoritative, refresh 30 seconds
   early and once on HTTP 401, then continue from the same offset.
8. **Partial results.** A failure after N pages returns N tracks with `isPartial = true`; a
   pathfinder failure falls back to the embed, which is flagged partial when it fills its
   100-entry page. The import UI reports "Imported X of Y" instead of claiming success.
9. **Scope.** Spotify playlists only. Album and single-track links keep using the embed. The web
   build keeps using the embed-only server scraper and therefore stays capped at 100.

## Consequences

- Positive: public playlists import completely without login, cookies or app credentials.
- Positive: no user token is stored; the anonymous session is memory-only and expires quickly.
- Negative: the flow depends on undocumented Spotify endpoints. The TOTP secret and the
  persisted-query hash rotate, so both need monitoring and occasional updates.
- Negative: Spotify's terms describe this access as unsupported. A kill switch back to the embed
  is one flag away, and the import degrades to a clearly-marked partial import.
- Negative: the web build remains capped at 100 until the Rust scraper grows the same flow.
- Follow-up: discover the persisted-query hash from the web-player bundle at runtime instead of
  pinning two constants.

## Compliance

- `SpotifyPlaylistClientTest` pins TOTP output, pathfinder parsing, offset paging,
  repeated-track preservation, the 100+ expansion and partial-failure behaviour.
- `ExternalPlaylistScraperSpotifyTest` pins that a pathfinder result wins over the embed and that
  partial results are propagated.
- No credential, cookie or token is written to disk or logs.
- `S17` documents the behaviour and its limits; this ADR records the endpoint choice.

---

<!-- doc-verified-against: a37feb7ca7d4b11ebfe1916f74210aaea54f91bf -->
