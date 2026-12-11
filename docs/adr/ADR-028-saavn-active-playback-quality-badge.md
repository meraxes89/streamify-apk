---
id: ADR-028
title: Single-authority ActivePlaybackQuality badge (engine-published truth)
status: Accepted
date: 2026-12-11
verified: de6d3496e8f75f0da4733dff911cb497360ad6de
---

# ADR-028: Single-authority ActivePlaybackQuality badge

## Context

1. **The badge joined two unrelated async flows:** `isUpgradingQuality` came
   from `StreamRepository.racingVideoIds`; the bitrate came from the Room
   `new_format` row. A detached win inserts the itag-0 320k row *before* the
   hot-swap runs, so an aborted/reverted swap left the player on 128k cached
   YouTube bytes while the row claimed 320k (false "High quality"), and a
   valid win with null metadata bitrate (#551) showed nothing despite the
   decoder reporting ~320k. Racing-clear and Room emission raced with no
   join: "Upgrading → disappears" was the generic failure shape.
2. **The 7 s ack timer existed only to hold that badge open** — a
   repository-side timeout propping up a presentation concern in the control
   plane, deleted once the badge stops reading the racing set.

## Decision

Phase 3 of the senior consolidation (`0027` + composeApp):

1. **One authority:** `ActivePlaybackQuality(playbackEpoch, mediaId, source,
   phase, verifiedBitrateBps)` in `domain`, exposed as
   `MediaPlayerInterface.activePlaybackQuality` (defaulted empty flow, like
   `audioPipeline`). The badge MUST read strictly from this state, never
   from a catalog row.
2. **Engine writers:** a process-wide `ActivePlaybackQualityState` holder in
   media3 is written by (a) the resolver — direct Saavn cache/row serves as
   IDLE/SAAVN, detached launches as RESOLVING, pinned-serves as IDLE with
   their source — adopting the adapter's epoch, and (b) the adapter —
   epoch-stamped clears on new instances, provenance reads at first
   READY (pin source + selected-track bitrate, phase-preserving after),
   PREPARING_SWAP on guard-Ready, LIVE_UPGRADED at promotion with the
   verified bitrate, and honest IDLE fallbacks on terminal abort, expiry,
   prepare exhaustion, NOT_PLAYING holds and revert. Stale-epoch writes are
   dropped by construction.
3. **Deterministic mapping:** `RESOLVING`/`PREPARING_SWAP` → "Upgrading
   quality"; otherwise verified ≥256 kbps → "High quality"; else Hidden.
   Aborted swaps therefore honestly report the YouTube bitrate (Hidden)
   even while Room holds the 320k Saavn row for the next play.
4. **Timer deleted:** `SaavnPendingAcks` and its 7 s timeout are removed;
   settlement ends `racingVideoIds` terminally on every path (the set
   survives repository-internally for stamp deferral). `settleSaavnUpgrade`
   keeps its contract minus the registry.
5. **Other surfaces unchanged:** `SharedViewModel.format` still feeds the
   Audio Pipeline catalog row, extract-source and the SoundCloud/MiniPlayer
   labels; the pipeline dialog additionally shows the live "Playing now"
   provenance beside the catalog row so disagreements are visible.
   Desktop MPV/wasm publish nothing (default flow) and the badge hides —
   accepted for this phase.

## Consequences

- Positive: the badge can no longer lie in either direction — no false
  High after aborts, no dropped High on null-metadata wins (the decoder's
  bitrate is the source), no Upgrading→Hidden flicker from flow races, and
  the 7 s timer plus its registry class are gone.
- Negative: until MPV/wasm publish provenance, those targets lose the
  badge tier they could previously show from the catalog row.
- The holder is a process-wide object (one adapter per process, mirroring
  `LiveStreamRegistry`); epoch monotonicity is what makes multi-writer
  publishes safe.

## Compliance

- `QualityBadgeTest` pins the mapping incl. the aborted-swap honesty case;
  `ActivePlaybackQualityStateTest` pins epoch adoption/stale-drop/provenance
  preservation; `AudioPipelineModelTest` pins the live-vs-catalog rows. The
  engine writes themselves are ExoPlayer-bound (CI compile + on-device, S06).
  The series applies cleanly on pristine `core@8413a25`.

---

<!-- doc-verified-against: de6d3496e8f75f0da4733dff911cb497360ad6de -->
