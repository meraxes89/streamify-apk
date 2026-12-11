---
id: ADR-027
title: Playback-epoch scoping and level-triggered pending hot-swap
status: Accepted
date: 2026-12-11
verified: 2a66c340e5609b5be2279fd7e786bd41152fd00a2e0a
---

# ADR-027: Playback-epoch scoping and level-triggered pending hot-swap

## Context

1. **Wins were fire-and-forget (Leg 3):** a detached Saavn win was evaluated
   exactly once at receipt (~0.4–2.5 s after track load). The single boolean
   guard conflated transient timing (buffering, paused start, mid-crossfade)
   with terminal blocks (cast, downloaded, live/video, <10 s remaining): any
   miss settled `ABORTED` with one undifferentiated DEBUG line, discarded a
   perfectly resolved URL, and — session pin + launched marker retained —
   could never retry that play.
2. **Not-current wins were dropped:** prefetch/precache/scan wins arriving
   before the track became current settled `ABORTED` silently. Sequential
   advance was rescued by fresh-load re-decision; crossfade advance was not —
   crossfade commit never cleared the precache-time pin/marker, so the
   precache-time YouTube decision governed the whole faded-in play.
3. **State was keyed by bare videoId:** pins and the LRU-16 launched-once
   marker leaked across distinct plays of the same song (repeat-one,
   stop→replay, same-track reload): one failed/succeeded launch decided
   every later play in the session window.
4. **Prepare had one 5 s shot:** a slow first READY (or drift re-seek) aborted
   the swap, and any pause/seek during prepare cancelled it the same way —
   indistinguishable in the logs.

## Decision

Phase 1 of the senior consolidation shipped the control plane (ADR-026,
`0025`). This ADR is its execution plane (`0026`, Android/Media3 only —
Desktop MPV and wasm keep the defaulted no-op members):

1. **Playback epochs:** the adapter owns a monotonic `activePlaybackEpoch`,
   bumped by a single `onNewPlaybackInstance` funnel at fresh loads,
   crossfade commits, repeat-one restarts and replay-after-end.
   `SaavnSessionPins` becomes epoch-aware: pins carry the epoch they were
   written under, `pinOf` returns null for stale-epoch entries (re-decide),
   first-writer-wins holds within an epoch, and `nextEpoch(mediaId)` rolls a
   track's epoch at fresh-load/precache boundaries. Crossfade commits
   *continue* the precache's pin epoch — the instance began at precache.
   The LRU-16 launched-once marker is deleted: the synchronous YouTube pin
   at launch is itself the dedupe (later chunk opens route by pin and never
   re-enter track-start until a new epoch drops it).
2. **Level-triggered pending swaps:** wins park in a two-entry
   `PendingHotSwapStore` (playing + precached track) instead of being
   evaluated once. `evaluatePendingSwap(trigger)` re-runs on win arrival,
   `STATE_READY`, play, crossfade commit/finalize, seek-settle (300 ms
   debounce) and retry backoff. The boolean guard becomes
   `SwapGuardDecision`: `HoldTransient` (not-ready/not-playing/crossfading/
   not-yet-current/swap-in-progress — ticket stays armed, logged once per
   epoch+reason) vs `AbortTerminal` (cast/downloaded/live-video/
   remaining-too-short/already-Saavn — settle ABORTED, no stamp). Unknown
   duration holds instead of terminally aborting on remaining=0.
3. **Bounded execution:** prepare budget is one 8 s READY window; pause/seek
   during prepare cancels the secondary player but keeps the ticket armed
   *without counting an attempt*. A genuine prepare failure counts one
   attempt — one retry after 3 s when ≥20 s remain, else the ticket drops
   and settles `REVERTED` (the existing transient stamp). Tickets expire
   after 90 s: expiry settles `ABORTED` and refreshes by proven catalogue id
   through the repository (stored `WON` resolution → one by-id round-trip,
   never a fresh search), which parks a fresh ticket on its win.
4. **Verified bitrate at commit:** the swap reads the secondary player's
   selected audio track bitrate at READY (fallback: claimed rendition
   bitrate, never a catalog guess) and records it for the Phase-3 badge
   authority. The 7 s pending-ack timer intentionally survives this phase —
   the badge still reads `racingVideoIds` until Phase 3 makes
   `ActivePlaybackQuality` the single authority and retires it.

## Consequences

- Positive: buffering/paused/crossfading wins complete the instant the
  player is ready and playing, with zero redundant network calls; precached
  wins survive crossfade commit; repeat-one and stop→replay re-decide
  cleanly; every guard outcome is one structured `SaavnQuality` log line
  with its exact reason.
- Negative: two hot-swap mechanics coexist until Phase 3 (event ack timer
  for the transitional badge, pending slot for execution); a held ticket
  keeps its ack outstanding, so the transitional badge can clear at 7 s
  while a paused ticket is still armed — Phase 3's phase machine resolves
  the presentation.
- The pending ticket carries no catalogue id by design: expiry refresh goes
  through `StreamRepository.upgradeCachedFormat`, which owns the stored
  resolution and its by-id path.

## Compliance

- `SaavnHotSwapGuardTest` pins the decision matrix (holds vs terminals,
  inclusive remaining boundary, unknown-duration hold, terminal precedence);
  `SaavnPendingSwapStoreTest` pins the two-slot store; `SaavnSessionPinsTest`
  pins epoch roll/staleness/first-writer-wins. The ExoPlayer-bound swap
  itself remains CI-compile + on-device verification (S06 convention), as
  does the expiry refresh. The series applies cleanly on pristine
  `core@8413a25`.

---

<!-- doc-verified-against: 2a66c340e5609b5be2279fd7e786bd41152fd00a -->
