---
id: ADR-025
title: Non-blocking JioSaavn race and zero-gap mid-playback hot-swap
status: Accepted
date: 2026-12-11
verified: 3292f752201d93c44ff23654e15a0a0e1f87ca19
---

# ADR-025: Non-blocking JioSaavn race and zero-gap mid-playback hot-swap

## Context

1. **Playback blocked on JioSaavn (#575, BitChord parity gap):** cold plays
   awaited the raced Saavn deferred for up to 2500 ms (`0002`) after
   `youTube.player()` returned, and cached YouTube hits blocked up to the
   1200 ms budget (`0008`). A slower-than-budget Saavn discarded its late
   hit and the whole play stayed on YouTube; the "Upgrading quality" badge
   (`racingVideoIds`, `0006`) therefore rarely survived into playback.
2. **Partial-cache and resume plays were excluded:** track-start resolution
   required a fully cached YouTube copy (`isFullyCached(mediaId, 0L)`) at
   position 0, so partially cached tracks and mid-track resumes never
   upgraded that play at all.
3. **Session pins are the corruption guardrail:** since #564 (`0013`),
   `SaavnSessionPins` are first-writer-wins so Opus and AAC bytes can never
   mix under one playback at unrelated byte offsets. Any mid-playback
   provider change must therefore happen at a player boundary under an
   explicit pin operation, never in the resolver while chunks serve.

## Decision

1. **First-past-the-post race (`0022`):** playback races (parallel and
   sequential, never downloads) get a 400 ms grace (`SaavnUpgradeBudgets.GRACE_MS`)
   once YouTube resolves; past it, the YouTube stream is emitted immediately
   and the race — born on a repository-owned detached scope, since a
   `coroutineScope` child would hold or die with the flow collector —
   settles detached within `FULL_MS`, owning its terminal attempt stamp,
   row insert and resolution record. `attemptParallelRace` defers its stamp
   while the videoId is still racing instead of poisoning the attempt store
   with a premature `NO_MATCH`. Detached wins publish exactly one
   `SaavnUpgradeEvent` on the new defaulted `StreamRepository.saavnUpgradeEvents`
   flow (replay 0, buffer 16, `tryEmit`); the consumer answers through the
   defaulted `settleSaavnUpgrade` ack (SWAPPED / ABORTED / REVERTED-stamps-
   transient), with a 7 s repository-side timeout so consumer-less targets
   never leak the racing badge.
2. **Zero-stall resolver (`0023`):** warm YouTube hits (full, partial, or a
   null-pin resume landing on cached bytes) launch one detached
   `upgradeCachedFormat(FULL_MS)` per session and serve YouTube at 0 ms —
   `BLOCKING_MS` drops to 0 and the stored-resolution tier collapses into
   the same detached attempt. The launch pins YOUTUBE synchronously before
   serving (session-scoped, cleared at the next fresh load): the pin records
   the provider actually serving, which is the #564 guard, not a permanent
   verdict. Cold YouTube serves pin the same way while a detached race is
   pending. `SaavnSessionPins` gains the one deliberate exception to
   first-writer-wins, `forcePin`, plus a per-session launched marker
   (`clear` resets both at the fresh-load boundary).
3. **Zero-gap dual-player hot-swap (`0024`):** `CrossfadeExoPlayerAdapter`
   subscribes to the event flow and, for the currently playing track only,
   prepares a secondary ExoPlayer muted ahead of the live position
   (`forcePin(SAAVN)` before prepare, 5 s `STATE_READY` bound), re-seeks to
   the live position under a ~125 ms ramp, promotes it (delegate swap +
   `AudioPipelineCollector.promote`), and settles SWAPPED so the badge
   clears only when the audio actually switches. Guards: not casting, not
   crossfading — with the ≥1500 ms post-transition settle waited out inside the swap, never an abort (most detached wins land 400–1500 ms after track load; review #576) — ≥10 s remaining
   (speed-scaled), not live/video/download-cached, play-when-ready, player
   READY. The outgoing player is retained paused for a 10 s watch window;
   an error inside it force-pins YouTube, restores the retained player at
   the failed position and settles REVERTED. Every transport entry point
   cancels the swap (pin restored synchronously on Main), and promotion
   rebinds loudness on the new `audioSessionId` via a dedicated
   `MEDIA_ITEM_TRANSITION_REASON_HOT_SWAP` transition that the handler
   treats as an effect rebind only — no tracking, recent-song, or
   queue-refill side effects. Next-track prefetch (`0009`) is retained
   unchanged: prefetched wins start on Saavn and need no swap.

## Consequences

- Positive: first audio on uncached and cached tracks never waits on
  JioSaavn beyond the 400 ms grace; late wins land mid-track instead of
  being discarded, and the badge stays lit until the swap completes or
  aborts. Partial-cache and resume plays upgrade in the same play.
- Negative: two players decode briefly during a swap and the outgoing
  player is held for the watch window; a pin flip during prepare relies on
  the buffered chunk runway plus synchronous cancel-on-seek rather than an
  atomic interlock with loader threads (documented residual window).
- The hot-swap is Android/Media3 only: Desktop MPV and wasm receive the
  defaulted (empty/no-op) members, apply detached wins from the next play,
  and compile untouched. Cast drops events while casting.

## Compliance

- `SaavnPendingAcksTest` (ack registry), `SaavnTrackStartDecisionTest`
  (zero-stall decision matrix) and `SaavnSessionPinsTest` (`forcePin`,
  launch-once) pin the pure decisions; `SaavnHotSwapGuardTest` pins the
  swap admission matrix including the 1500 ms / 10 s boundaries. The
  adapter swap itself is ExoPlayer-bound (no unit harness, per S06) and is
  verified by CI compile plus on-device checks.
- The series applies cleanly in order on pristine `core@8413a25`;
  toggle-off (either JioSaavn pref) and downloads keep the legacy flow
  byte-identical — every new path sits behind the existing gates.

---

<!-- doc-verified-against: 3292f752201d93c44ff23654e15a0a0e1f87ca19 -->
