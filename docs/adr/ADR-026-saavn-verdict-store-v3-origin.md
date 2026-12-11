---
id: ADR-026
title: Versioned, origin-aware Saavn verdict store (saavn_attempt.db v3)
status: Accepted
date: 2026-12-11
verified: aaec0200a638151d523dd89a7df3165cdd1c9a27
---

# ADR-026: Versioned, origin-aware Saavn verdict store (saavn_attempt.db v3)

## Context

1. **Unversioned verdicts froze cached tracks forever (H1):** a stored
   `BITRATE_REJECTED` verdict short-circuited every later warm-play upgrade
   while `judged_against_bps` equalled the warm row's bitrate — a static DB
   field — with no TTL, no expiry and no deletion path. Verdicts written by
   the pre-0019 self-judging bug (a `WON` track judged against its own
   itag-0 320 kbps row) persisted indefinitely, while the cold `getStream`
   race consults no verdict at all — which is why clearing the player cache
   "fixed" plays that warm serves never upgraded.
2. **Background work taxed foreground plays (H3):** next-track prefetch and
   the library scan run the same `doUpgrade` and could stamp the persistent
   4-hour `NO_MATCH` (including on thrown network exceptions, misclassified
   as catalogue misses) before the user ever pressed play.
3. **Provenance leak in the legacy fall-through:** past the cached span, the
   resolver's plain-key row serve would serve a mid-session-inserted itag-0
   Saavn row's URL under the plain `videoId` key, mixing encodings the
   session pins (#564) exist to keep apart.

## Decision

1. **Schema v3 + atomic purge (`0025`):** `saavn_attempt.db` bumps to v3.
   `saavn_resolution` gains `rule_version` (default 1) and `expires_at_ms`
   (default 0). The v2→v3 migration purges, in the same upgrade, every
   `BITRATE_REJECTED` verdict with `rule_version < CURRENT_SAAVN_VERDICT_RULE_VERSION`
   (2) — pre-0019 poison included — and every `NO_MATCH` attempt stamp.
   `WON` resolutions survive as catalogue facts. Fresh installs create the
   v3 shape directly (the v1→v2 step creates the table already versioned,
   so no ALTER is ever applied twice).
2. **Bounded, versioned verdicts:** `isBitrateVerdictCurrent` requires all
   three: rule version equals the current version, `judgedAgainst == warm
   row bitrate`, and `now < expiresAtMs`. New rejections stamp
   `expiresAtMs = now + 14 days`; `WON` rows carry `expiresAtMs = 0`. A
   rejection is never persisted against a Saavn row itself
   (`shouldPersistBitrateVerdict` requires `itag > 0` or no row snapshot) —
   self-rejection is structurally impossible, not just unlikely.
3. **Origin-aware stamping:** `doUpgrade` takes an `UpgradeOrigin` —
   `FOREGROUND_PLAY` (resolver/plays, authoritative), `NEXT_PREFETCH`,
   `LIBRARY_SCAN`. Only foreground misses write the persistent `NO_MATCH`
   stamp; background misses land in a 30-minute in-memory
   `BackgroundMissCache` that foreground plays never consult (and that
   throttles only further background work). The origin threads through the
   parallel-race and detached-settlement paths (`getStreamInternal`), so
   no stamp site can bypass it. Every other outcome stamps from any origin.
4. **Honest exceptions:** a thrown resolve in `attemptSaavnOnly` (network
   IOException, HTTP 429/5xx, parse failure, timeout) stamps
   `TRANSIENT_ERROR`; only a clean null — HTTP 200 with zero usable
   candidates — is `NO_MATCH`.
5. **Strict pinned provenance:** while a session is pinned YOUTUBE, the
   plain-key resolver serve ignores itag-0 rows entirely
   (`pinnedYouTubeMayServeRow`): the row is skipped and the cold resolve
   re-fetches YouTube bytes; if that race still wins Saavn inside the
   pinned session, the chunk open fails instead of mixing encodings — the
   hot-swap promotion (the one legitimate pin flip) is the retry path.

## Consequences

- Positive: cached libraries converge again — poisoned verdicts and stale
  miss stamps are gone in one migration, real verdicts expire in 14 days,
  background speculation cannot freeze a foreground play, and network
  trouble no longer masquerades as a catalogue miss.
- Negative: the one-time purge also drops legitimate pre-v3 rejections and
  unexpired misses; affected tracks simply re-attempt once on their next
  play/sweep. The background miss cache is process-scoped (like the circuit
  breaker), so a restart re-allows background retries immediately.
- Scope is deliberately Phase 1 of the senior consolidation: the
  epoch-scoped pending hot-swap and the single-authority badge follow as
  separate patches; `racingVideoIds` and its 7 s ack timer are untouched
  here, and no module extraction happens in this phase (deferred until the
  behaviour is correct and stable on device).

## Compliance

- `JioSaavnUpgradePolicyTest` pins verdict currency (rule version, expiry
  boundary, judged-against equality), the self-rejection guard, the
  origin stamp matrix and the background miss cache TTL;
  `SaavnResolutionStoreTest` pins the new fields' round-trip;
  `SaavnPinnedServeTest` pins the provenance predicate. The SQLite
  migration itself runs on first launch after upgrade (Android actual) and
  is verified on device; the series applies cleanly in order on pristine
  `core@8413a25`.
- Toggle-off (either JioSaavn pref) and downloads keep the legacy flow
  byte-identical: verdicts are only consulted behind the existing gates.

---

<!-- doc-verified-against: aaec0200a638151d523dd89a7df3165cdd1c9a27 -->
