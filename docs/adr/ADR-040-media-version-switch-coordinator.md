# ADR-040: Epoch-fenced per-track audio↔video switching (`MediaVersionSwitchCoordinator`)

* Status: Accepted
* Date: 2026-12-19
* Verified against: `36f3442d74f4b4564a8b22a1ce631db0c291b026`

## Context

Users switching between audio and music-video playback from the player's 3-dots menu (`NowPlayingBottomSheet` / `IosContextMenu`) need smooth visual continuity inspired by BitChord's video transition: a travelling scrubber sheen during resolution, a continuous backdrop texture crossfade from the artwork mesh to the darker frosted cover behind the video, a first-frame loading shutter, and a collapse-safe fade into the compact Lyrics/Queue thumbnail.

A naive port hits three architectural traps in Streamify:

1. **Global setting pollution:** Wiring the 3-dots toggle to the persisted `watchVideoInsteadOfPlayingAudio` DataStore preference silently forces every subsequent track in the queue to switch modes (unexpected mobile-data video downloads or unwanted audio-only fallbacks).
2. **Stale position capture and arbiter bypass:** Sampling `positionMs` at tap time causes an audible rewind equal to the network resolution RTT (often 1–2 s). Calling the player directly bypasses S06 Part 2's `PlaybackCommandArbiter` leases (`VAULT_QUARANTINE`, `LISTEN_TOGETHER_GUEST`, `CONNECT_REMOTE_CONTROLLER`).
3. **`SurfaceView` clipping artifacts during collapse:** On Android, `SurfaceView` punches a Hardware Composer hole behind the Compose window, causing black-box flashes or unclipped corners while animating `alpha` or `RoundedCornerShape(10.dp)` scaling during `MAIN ↔ QUEUE/LYRICS` transitions.

## Decision

Introduce a single epoch-fenced `MediaVersionSwitchCoordinator` driving four synchronized UI channels without mutating global preferences or bypassing S06 playback authority:

1. **Ephemeral per-track override (`TrackMediaModeOverride(queueItemId, mode)`):**
   - Keeps `watchVideoInsteadOfPlayingAudio` strictly as the global default.
   - Automatically clears whenever `queueItemId` changes so the next track always follows the global default.
2. **Epoch-fenced async resolution and live-position atomic commit:**
   - State machine (`MediaVersionSwitchState`): `IDLE`, `RESOLVING_STREAM`, `SWAPPING_PLAYER`, `WAITING_FIRST_FRAME`, `FAILED`, fenced by `(queueItemId, switchEpoch)`.
   - On tap (Frame 0), increments `switchEpoch`, snapshots `anchorQueueItemId`, emits `RESOLVING_STREAM` immediately, and starts background lookup on `Dispatchers.IO` while the current track keeps playing uninterrupted.
   - If the track changes or a newer switch starts mid-resolve, the stale result is dropped silently (`VIDEO_SWITCH_STALE_DROP`).
   - At commit time, samples live `playbackStateReader.sampleHardwarePositionMs()` and `playWhenReady`, then dispatches a single `PlaybackCommand.SwapMediaVersion` through `PlaybackCommandArbiter` reusing `CrossfadeExoPlayerAdapter`'s atomic `setMediaItem(item, startPositionMs, playWhenReady)` + `PendingLoadTargetTracker` coalescing path.
   - Lifts the shutter on `onRenderedFirstFrame()` or a bounded `4_000 ms` watchdog (`VIDEO_FIRST_FRAME_TIMEOUT`) so a spinner can never stick permanently.
3. **Four synchronized UI channels (pure KMP where applicable):**
   - **`AppleMusicThinSlider` (`MixSheen` + `fillFactor`):** `loading: Boolean = false`, `600 ms` minimum hold (`TimeSource.Monotonic`), `450 ms` `FastOutSlowInEasing` fill retraction, zero-idle-cost `MixSheen` (`1_000 ms` reverse sweep, `0.34f` band), static `0.55f` tint under `LocalReduceMotion`.
   - **Backdrop texture crossfade (`meshAlpha`):** Replaces the hard `if (meshPage)` mount/unmount with a `360 ms FastOutSlowInEasing` fade over the darker frosted artwork backdrop; unmounts `AppleMusicMeshBackdrop` once `meshAlpha == 0f` to reclaim GPU budget for hardware video decode. Drives `LocalChromeSoftened` / `LocalPlayerChrome` contrast over the same curve and passes `preferOpaqueOverVideo = isVideoBackdrop && !showVideoLoadingShutter` to `IosMenuOverlayHost`.
   - **Collapse-safe video viewport (`TextureView` inline + `VideoLoadingBackdrop`):** 3-layer stack inside the Unified Chrome Shell (`still artwork` → `TextureView` video fading in `360 ms` and fading out via `(1f - collapseProgress() * 2f).coerceIn(0f, 1f)` → `VideoLoadingBackdrop` black + `36.dp` white spinner shutter). Fullscreen remains eligible for `SurfaceView` if DRM/HDR requires it.
   - **Contextual 3-dots row (`NowPlayingBottomSheet`):** Dynamic **Switch to video** / **Switch to audio** row rendered inside both `IosMenuPopover` and `HeldContextMenu`, disabled with `Switching…` while `RESOLVING_STREAM`.

### Explicitly excluded

- BitChord's Automix beat-synced `MixPulse` (separate Automix feature once beat-grid timestamps exist).
- Dual-ExoPlayer shadow-buffering for zero-ms audio↔video cutover (risks hitting 4-decoder SoC ceilings and ~35 MB extra RAM; revisit only if `VIDEO_SWITCH_COMMIT_GAP_MS` p95 exceeds `400 ms` on device telemetry).
- Rewriting `TimelineMediaPlayerViewWithSubtitle` beyond minimal `TextureView` / first-frame callback wiring.

## Consequences

- **Positive:** Per-track switches never pollute global DataStore settings; slow networks never cause audible rewind on commit; active S06 leases reject conflicting swaps cleanly; collapsing into Lyrics/Queue produces crisp static thumbnails with zero `SurfaceView` artifacts; idle playback incurs zero infinite-animation overhead.
- **Negative:** Adds a small amount of state plumbing across `core/domain`, `core/data`, `core/media/media3`, and `composeApp`; single-player atomic swap introduces a brief decode/buffer gap (monitored by `VIDEO_SWITCH_COMMIT_GAP_MS`).
- **Telemetry tripwires:** `VIDEO_SWITCH_COMMIT_GAP_MS`, `VIDEO_FIRST_FRAME_TIMEOUT`, `VIDEO_SWITCH_STALE_DROP`.

## Compliance

- `commonTest` gates: per-track override auto-clear (`V1`), stale epoch drop (`V2`), live-position commit (`V3`), lease conflict & `4_000 ms` watchdog (`V4`), and `600 ms` minimum sheen hold (`V5`).
- Device/runtime gates: 120 Hz visual parity + collapse fade (`V6`) and Reduce Motion / KMP target parity (`V7`).

---
<!-- doc-verified-against: 36f3442d74f4b4564a8b22a1ce631db0c291b026 -->
