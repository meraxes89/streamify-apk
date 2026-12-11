---
id: ADR-031
title: Issue #578 fixes — paused/pre-READY swap races, badge settles, wiring tests
status: Accepted
date: 2026-12-11
verified: 0f17376e7691bfcf90e918b94978538fcfab786a00
---

# ADR-031: Issue #578 fixes — paused/pre-READY swap races, badge settles, wiring tests

## Context

The external review in #578 (of #577, patches 0025–0029) found the design
sound but four must-fix wiring defects, eight should-fixes, and six
nice-to-haves. This patch (`0030` + composeApp) closes them in one batch:

1. The async download check could start a swap while paused/on the wrong
   player (re-validated only ticket id + track).
2. Precached sequential promotion evaluated before READY and stranded the
   parked win (no READY ever re-fires for a reused precached player).
3. Pause/stop mid-prepare left PREPARING_SWAP spinning (the KeptArmed
   publish sat behind the cancelled-coroutine early return).
4. Resolver publishes wrote catalog bitrates into `verifiedBitrateBps`,
   and a pinned refresh could erase a true LIVE_UPGRADED badge.

## Decision

1. **Revalidation predicate:** `shouldStartSwapAfterDownloadCheck` (pure,
   unit-tested) gates the async branch on epoch + player identity, ticket
   still-armed, playWhenReady, not crossfading/casting, READY and not
   already swapping; the downloaded-abort branch re-checks ticket identity
   before removing anything. `startPendingSwap` refuses double-start.
2. **Precached promotion:** scheduled (0 ms) evaluation after the load
   transitions, plus an explicit epoch bump + provenance publish at
   promotion; sequential precache promotion no longer rolls the pin epoch
   twice (precache peek skips the funnel roll), and `finalizeCrossfade`
   bumps via the funnel (pin epoch continues) with provenance published.
3. **Badge settles on every exit:** KeptArmed publishes IDLE before the
   cancelled-coroutine gate (non-suspending, safe); `stop()` publishes
   IDLE; pause evaluates after cancelling; prepare-retry backoff publishes
   IDLE. Swap completion re-evaluates (`swap_finished`) so SWAP_IN_PROGRESS
   holds are never dropped triggers. STATE_READY evaluates are suppressed
   while a seek-debounce job is pending. Seek-to-0 and same-item
   seekTo(0) roll a new playback instance. At track commit the badge
   enters RESOLVING when the incoming track is already racing (precache
   wins are no longer badge-invisible), and the racing collector also
   promotes IDLE→RESOLVING on race gain.
4. **Verified means verified:** resolver publishes carry null bitrate;
   the holder's atomic `publishFromResolver` never downgrades
   LIVE_UPGRADED/PREPARING_SWAP to IDLE for the same track+epoch and never
   replaces a verified bitrate with null; all holder writes are single
   atomic `update` blocks with the stale floor at `adapterEpoch`.
   `verifiedBitrateOf` prefers the selected track's format.
5. **Precache origin decided (was residual #5):** FIXED, not accepted —
   pin epochs record their kind (`nextEpoch(isPrecache)` at precache
   creation); resolver launches on precache epochs use
   `UpgradeOrigin.NEXT_PREFETCH` via the new defaulted
   `upgradeCachedFormatForOrigin`, so precache speculation can no longer
   stamp a persistent foreground miss.
6. **Wiring tests (#12):** migration SQL extracted to pure
   `SaavnStoreMigrations` (Android executes verbatim) with v1/v2/v3-shape
   pins; revalidation predicate matrix; future-dated verdict/attempt/miss
   records never read as fresh; miss-cache tail-refresh at cap. Remaining
   untestable-without-ExoPlayer wiring (evaluate/promotion execution) is
   documented, not claimed.
7. **Small fixes:** evicted pending tickets settle ABORTED (store returns
   evicted ids); ramp-abort volume restore gated on `rampStarted`; expiry
   yields to an in-flight swap; dead `mediaId` ticket field was already
   removed in `0029`; pipeline dialog `dismissOnClickOutside = true` for
   Desktop/iOS; AppleMusic now uses the shared `AudioOutputSheetHost`
   (override params) instead of hand-copying the stacking wiring.

## Consequences

Paused/pre-READY/crossfade races terminate in honest badge states with
the ticket armed, precached wins complete on sequential promotion, and
the badge's verified bitrate can only come from a decoder read. Accepted
residuals carried from ADR-029/030 unchanged: pin flip at prepare start
(required for the secondary to prepare Saavn bytes), expiry refresh
behind attempt TTLs, service transient propagation without an HTTP-fake
unit harness.

## Compliance

- `SaavnStoreMigrationTest`, revalidation matrix in
  `SaavnHotSwapGuardTest`, future-dated cases in
  `JioSaavnUpgradePolicyTest`; series applies cleanly on pristine
  `core@8413a25`. Engine paths remain CI-compile + on-device verification.

---

<!-- doc-verified-against: 0f17376e7691bfcf90e918b94978538fcfab786a00 -->
