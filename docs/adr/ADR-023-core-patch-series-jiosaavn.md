---
id: ADR-023
title: Ordered core patch series and default-on JioSaavn 320 kbps AAC provider
status: Accepted
date: 2026-12-10
verified: 5fe39fabd2e74258f5fc5400373db15b584fc8b0
---

# ADR-023: Ordered core patch series and default-on JioSaavn 320 kbps AAC provider

## Context

1. **Monolithic `core.patch`:** Streamify's divergence from upstream
   `maxrave-dev/core` (pinned `8413a25`) lived in one 255 KB / 5,692-line
   `core.patch` applied by 7 workflows. Every `core/` change — however
   small — churned the same file, with no per-change inventory.
2. **BitChord JioSaavn provider:** BitChord serves JioSaavn AAC streams
   (320 kbps rendition rewrite, DES-encrypted media URLs, collision-guarded
   track matching) ahead of its YouTube source under a strict quality floor,
   with automatic fallback on any miss. Streamify resolves every stream
   through `StreamRepositoryImpl.getStream`, which is the single chokepoint
   for Android Media3, downloads, Desktop MPV and Cast.

## Decision

1. **Patch series:** Replace `core.patch` with `patches/core/*.patch`,
   applied in filename order to the pristine pinned submodule by every CI
   shard and documented in `patches/core/README.md` (inventory table:
   filename, purpose, affected `core/` modules/files, removal/upstream
   status). `0001-base-core.patch` is the former `core.patch`, moved
   verbatim. Numbers are append-only; the submodule pin never moves as part
   of a patch change, and `core/` is edited only locally to generate a
   patch, then reset. The JioSaavn integration ships as
   `0002-jiosaavn-stream-provider.patch`.
2. **Provider placement:** The JioSaavn client, pure-Kotlin DES/ECB decrypt
   and the track-matching subset live in `core/service/kotlinYtmusicScraper`
   (commonMain, existing Ktor engine); a `resolveJioSaavnStream` entry point
   and an `ExtractSource` record passthrough are added to `YouTube`.
   `StreamRepositoryImpl.getStream` races the lookup against
   `youTube.player` under a 2.5 s bound (sequential after the YouTube
   response when no local `SongEntity` row exists) and falls back
   transparently on miss, timeout, catalogue ambiguity or insufficient
   bitrate.
3. **Win rule (as in BitChord):** JioSaavn replaces the YouTube format only
   when a matched stream reports `> 96` kbps **and** gains at least 96 kbps
   over the actual YouTube format bitrate — 320 kbps AAC displaces ~160 kbps
   Opus but never Premium 256 kbps Opus. A rendition with unknown bitrate
   never wins. The `_320` CDN rewrite happens only when the catalogue
   reports `320kbps == "true"`; offered bitrates are never relabelled.
4. **Gate and cache:** Attempted only when the new `jioSaavnEnabled`
   preference is on (**default `true`**), the request is not video/muxed,
   and the effective (download or playback) quality is above Low/Medium.
   A win inserts the JioSaavn `NewFormatEntity` before emitting, so the main
   player's quality label (read off the format flow) updates to the served
   bitrate exactly as in BitChord. Toggling the preference expires all
   cached `new_format` rows. `*.saavncdn.com` URLs bypass the YouTube
   `is403Url` HEAD probe, which would false-reject them.
5. **Matching subset:** Only the judgement core is ported — searchable-title
   parsing (packaging stripped, version markers kept), shared-artist check,
   ±3 s duration window, conflicting-album rejection and the
   uniquely-most-credited rescue. Unicode normalization is a common-code
   Latin diacritic fold (no `java.text.Normalizer` in commonMain); the
   romaji/other-script query rescue is deferred. Catalogue requests send
   BitChord's Indian egress headers (`X-Forwarded-For`/`X-Real-IP`,
   `explicit_content=1` cookie).

## Consequences

- Positive: Each future `core/` change is one reviewable, inventoried file;
  Phase 1 of #541 is a byte-identical move with zero behaviour change.
- Positive: Default-on 320 kbps AAC where the catalogue genuinely matches,
  with bounded latency and automatic YouTube fallback everywhere else.
- Negative: Patch order is now load-bearing across files; renumbering a
  shipped patch requires a dedicated rebuild commit.
- Negative: `ExtractSource` is process-memory only, so a cached JioSaavn row
  replayed in a later process shows no source in the info sheet; Saavn CDN
  URLs are cached for 1 hour.
- Negative: The matcher subset and diacritic-only normalization will miss
  some matches the full BitChord matcher accepts — misses fall back to
  YouTube rather than playing a wrong recording.

## Compliance

- Phase 1: sha256 of `0001-base-core.patch` equals the retired `core.patch`;
  `git apply --check` of the series passes on pristine `core@8413a25`.
- Phase 2: unit tests pin DES decryption, rendition selection, explicit
  ordering, matcher collision cases and the gate/win policy
  (`core/service/kotlinYtmusicScraper/src/commonTest/`,
  `core/data/src/jvmTest/`).
- Phase 3: settings toggle + mismatch-warning tests; S10/S12/S23 updated in
  the commits that change them.

---

<!-- doc-verified-against: 5fe39fabd2e74258f5fc5400373db15b584fc8b0 -->
