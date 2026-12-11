---
id: ADR-030
title: Review batch 2 — transient error channel, epoch funnel, pending hygiene
status: Accepted
date: 2026-12-11
verified: 0354e748a86c62895731ec9669d99bbe9ed5dfa90
---

# ADR-030: Review batch 2 — transient error channel, epoch funnel, pending hygiene

## Context

Batch 1 (ADR-029) fixed the Criticals. The review's remaining Highs/Mediums
clustered around error classification honesty and epoch/pending coverage:

1. **Dead honest-classification (0025 High):** `JioSaavnService` swallowed
   every network/HTTP/parse failure into empty/null, so fast failures still
   stamped persistent `NO_MATCH` (and reset the circuit breaker); by-id fast
   failures additionally deleted the proven resolution before falling through.
2. **Epoch funnel misses:** index-presetting callers (seek/skip/set/remove)
   defeated the `currentMediaItem` comparison, so most fresh loads never
   bumped; precached-player promotion via load never re-fired `STATE_READY`
   (lost wakeup); `finalizeCrossfade` never bumped; the pin-epoch roll ran
   before cancelling the in-flight swap, letting its finally stamp a
   YouTube pin under the new epoch.
3. **Pending hygiene:** library-scan wins for non-queued tracks parked
   tickets and could evict the playing track's at cap-2 (silently);
   replay-after-end evaluated at remaining=0; expiry ran before the
   swap-in-progress hold; ramp aborts left outgoing volume stomped; raw
   MediaSession seeks bypassed cancel/debounce.
4. **Single-flight origin capture:** a foreground play joining a background
   leader inherited background stamp routing.

## Decision (`0029`)

1. **Transient channel:** `SaavnTransientException` replaces swallow-to-null
   in `searchSongs`/`fetchSong` (network, non-200, parse). `resolve`
   aggregates transient failures across queries/details fallbacks and
   rethrows only when nothing resolved — a search-row win still wins.
   Race deferreds complete exceptionally; grace awaits catch transient as
   race-loss but still launch settlement (which stamps TRANSIENT
   origin-routed); by-id fast failures now stamp transient and preserve
   the resolution (deletion only on clean null = catalogue row gone).
2. **Epoch funnel completeness:** loads compare against a tracked
   `loadedMediaId` (set by loads and `onNewPlaybackInstance`), not the
   caller-preset playlist index; `finalizeCrossfade` bumps via the funnel
   (pin epoch continues); precached-player promotion publishes provenance
   and evaluates explicitly (no READY will fire); the funnel cancels the
   in-flight swap *before* rolling the pin epoch.
3. **Pending hygiene:** only playlist/current-track wins park (others
   settle ABORTED immediately, row applies next play); store upserts move
   to tail and evict eldest-first but never the protected (playing)
   entry; `PendingHotSwap.mediaId` (never read) removed; expiry is checked
   after the swap-in-progress hold; ramp abort restores outgoing volume;
   raw seeks (position discontinuity) cancel + schedule the same debounced
   evaluation as adapter seeks.
4. **Origin-keyed single-flight:** foreground and background attempts run
   under separate keys (`fg:`/`bg:`), so a foreground play never inherits
   a background leader's stamp routing. Duplicate inserts across classes
   are idempotent replaces; events upsert the same pending slot.
5. **Dead code removed:** `SaavnSessionPins.clear()` (no callers) and the
   `alreadyLaunched` decision parameter (hardcoded false in production;
   the synchronous pin is the dedupe).

Accepted residuals (unchanged, documented in ADR-029): pin flips at
prepare start (the secondary must resolve Saavn bytes to prepare at all);
resolver precache launches stamp FOREGROUND (the shared factory cannot
distinguish precache players — with the transient channel, only clean
misses now stamp); expiry refresh can no-op behind attempt TTLs.

## Consequences

Fast network failures no longer freeze tracks for 4 hours from any entry
point, by-id identities survive network blips, every playback-start path
rolls epochs, and pending tickets cannot be evicted out from under the
playing track by background speculation.

## Compliance

- `SaavnPendingSwapStoreTest` gains protected-eviction coverage;
  `SaavnTrackStartDecisionTest`/`SaavnSessionPinsTest` updated for the
  removed dead plumbing. Service transient propagation is exercised only
  via existing parse suites (the HTTP client has no fake harness; no new
  dependency added for one). Series applies cleanly on pristine
  `core@8413a25`; engine paths pending CI + on-device verification.

---

<!-- doc-verified-against: 0354e748a86c62895731ec9669d99bbe9ed5dfa90 -->
