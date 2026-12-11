---
id: ADR-029
title: Review-driven critical fixes for the Saavn consolidation (0025–0027)
status: Accepted
date: 2026-12-11
verified: 8a75fc7b50ec4944e4b066cb1eb6d0183c117a8a
---

# ADR-029: Review-driven critical fixes for the Saavn consolidation (0025–0027)

## Context

An elite read-only review of the Phase 1–3 branch (four independent
reviewers) found defects the unit suites cannot see — they pin pure
functions, not wiring. The Criticals:

1. **Compile break:** `evaluatePendingSwap` (non-suspend, called from player
   listeners) called the suspending `CacheRepository.getAllCacheKeys`.
2. **Pinned-session strand loop:** the ADR-026 `IOException` throw assumed
   hot-swap promotion is the retry path; after revert/prepare-exhaustion no
   ticket exists, the pin stays YOUTUBE over an itag-0 row, and every chunk
   past the cached span deterministically re-throws.
3. **Badge stuck on RESOLVING:** a lost detached race emits no event, and
   nothing published a terminal state — STATE_READY provenance preserved
   the phase forever.
4. **Ack-timer deletion broke internal consumers:** settlement ending
   `racingVideoIds` at emit time raced the resolver's pin guards and the
   parallel-race stamp deferral, which read the flag across suspends.
5. **Crossfade wrong-player abort:** mid-fade evaluation read remaining
   from the outgoing player for the incoming ticket and judged
   `REMAINING_TOO_SHORT` before the crossfade hold.

## Decision (`0028`)

1. **Suspend restructure:** the download-bytes check moves to the Ready
   branch only, inside a coroutine (`startPendingSwapWhenDownloadChecked`),
   re-validating ticket/track/swap state before starting; `startPendingSwap`
   refuses double-start. Guard order puts `CROSSFADING` hold before the
   remaining check, and evaluation reads duration/remaining from the
   timeline (incoming) player with no global `cachedDuration` fallback.
2. **YouTube-only escape:** `StreamRepository.getYouTubeStreamOnly`
   (defaulted) runs the normal resolve with the Saavn race skipped
   (`forceYouTube` in `getStreamInternal`). The resolver's pinned-winner
   branch serves that URL under the plain key; only its failure throws.
   The session can never strand.
3. **RESOLVING terminates:** the adapter collects `racingVideoIds`; when
   the set no longer holds the current track, no pending ticket exists and
   the holder still says RESOLVING for this epoch, it publishes honest
   IDLE. Pause cancels and prepare-retry backoff likewise publish IDLE
   instead of spinning in PREPARING_SWAP; replay-after-end evaluates only
   after the seek/play (its stamp previously aborted the re-armed ticket).
4. **Ack hold restored, repurposed:** `SaavnPendingAcks` returns with a
   20 s timeout documented as an *internal-consumer* hold (pin guards +
   stamp deferral read the flag across suspends; covers the 8 s prepare
   plus drift re-ready). The badge does not read the flag (ADR-028 stands);
   settlement re-begins racing at emit and ends it on ack/timeout.
5. **Holder floor:** `publish` drops writes behind `adapterEpoch` itself
   (survives `clear()`), and resolver writes are dropped when a different
   track already owns the epoch's badge (precache writes cannot overwrite
   the playing track).

## Consequences

- The branch compiles (pending CI), the pinned session always has a
  serving path, lost races settle the badge, and the pin/stamp internal
  contracts regain the hold they were written against.
- Accepted residuals (tracked for the next batch, not this patch):
  service-layer error swallowing still misclassifies fast network failures
  as `NO_MATCH` (needs a sealed resolve outcome channel), single-flight
  leader origin capture, resolver precache launches stamping FOREGROUND,
  epoch-funnel misses on index-presetting load paths, and precached-player
  promotion without a fresh READY trigger.

## Compliance

- `SaavnHotSwapGuardTest` gains the crossfade-before-remaining precedence
  case; `ActivePlaybackQualityStateTest` gains stale-after-clear and
  other-track resolver-drop cases; `SaavnPendingAcksTest` is restored with
  the registry. The series applies cleanly on pristine `core@8413a25`;
  engine paths remain CI-compile + on-device verification (claims in
  ADR-026/027/028 and the changelog are corrected where they overstated
  on-device verification).

---

<!-- doc-verified-against: 8a75fc7b50ec4944e4b066cb1eb6d0183c117a8a -->
