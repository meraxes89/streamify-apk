---
id: S06
title: Playback engine
tier: client
status: active
owner: playback
sources: [core/media/media3/, core/data/src/androidMain/kotlin/com/maxrave/data/mediaservice/, core/domain/src/commonMain/kotlin/com/maxrave/domain/mediaservice/]
tests: [core/media/media3/src/test/]
---

# S06 — Playback engine

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Media3 player instances, crossfade automaton, focus/ducking, queue orchestration and playback state machine.

## Does not own

- DSP kernels (S08), desktop playback (S07), resolver (S12).

## Current truth

- Android playback runs two players during crossfade; settings are sampled per buffer by processors.
- `ArtworkEnrichingPlayer` (`SimpleMediaService` in `core.patch`) proactively prefetches on `delegate` transitions, normalizes bitmaps to opaque `<=512px` JPEG `artworkData`, enriches `getMediaMetadata()`/`getCurrentMediaItem()`/`getMediaItemAt()`, emits `onEvents(EVENT_MEDIA_METADATA_CHANGED)`, and logs platform `MediaMetadata` keys; `CoilBitmapLoader` normalizes hardware/alpha bitmaps to opaque `ARGB_8888`.
- `CrossfadeExoPlayerAdapter` (`core.patch`) consolidates its 5 `DataStoreManager` preference collectors into one `Dispatchers.IO` `combine(...).distinctUntilChanged()` stream (`CrossfadePrefsSnapshot`) and gates `triggerPrecachingInternal()` on `internalPlayWhenReady` so idle cold-start queue restoration does not spin up extra precache `ExoPlayerImpl` instances.
- Every Now Playing style offers a **Best Part** pill under the artwork (`BestPartPill` in `composeApp`, slotted per style): it seeks to the most-replayed stretch of the track, resolved composeApp-locally in `data/bestpart/` from youtube.com's anonymous `next` heat curve (peak-over-trend in `BestPartPicker`) or, failing that, the chorus in the synced lyrics the player already loaded; it hides once heard, during crossfade, in PiP, and on live streams, and never shows a guessed point. Non-YouTube tracks (SoundCloud style, local files) resolve from the chorus alone with no fetch. Curve answers persist in a versioned `BrainSegmentWriter` snapshot (30 d positive / 7 d negative TTL, failures uncached, corrupt snapshots quarantined) over the in-memory cache, and the Settings **Best Part button** toggle persists in a sibling snapshot (default on) — both without a `core/` DataStore change.
- Audio pipeline telemetry (#543 Phase 1, `0003-audio-pipeline-telemetry.patch`): `CrossfadeExoPlayerAdapter.createExoPlayerInstance` attaches an `AnalyticsListener` to every player it builds (input format, decoder name, AudioTrack config); events land in the pure-Kotlin `AudioPipelineCollector` (`core/domain`) keyed by player identity and publish only for the current player, with recorded facts republished at each promotion (initial load, precache promote, `finalizeCrossfade`, `commitIncomingAsCurrentInternal`) and unpublished while Cast owns playback (`setCastActive`). Other backends keep the default null flow.
- Float32 bridged DSP chain (#547 Phase 1, `0004-float32-precision-dsp.patch`): `createExoPlayerInstance` brackets the processor chain with `Float32HeadBridgeAudioProcessor`/`Float32TailBridgeAudioProcessor` (tail TPDF gated by `isAnyDspActive`: EQ non-flat, effects on, 8D set, boost ≠ unity, sleep fade < 1, speed/pitch ≠ 1, crossfade filter engaged) — the chain is SilenceSkipping → head bridge → EQ → Echo → Reverb → Crossfade → SleepFade → Sonic → 8D → VolumeBoost → PeakLimiter → tail bridge (silence skipping first because media3's processor is PCM16-only and would silently deactivate behind the head bridge; Sonic accepts float and stays after the sleep fade), all float between the bridges, sink deliberately on its PCM16 branch (media3 drops chain processors on the float branch). Phase 3 (`0005-float-track-policy.patch`): per-player `AudioOutputPolicy` (speaker never; BT >16-bit codec always; external only when PCM_FLOAT advertised) switches the tail bridge to Float32 identity so the provider opens a float AudioTrack under that route with DSP intact — decoder input stays PCM16 so the sink never takes its chain-dropping branch. See S08 for the processor contracts.
- Audio Pipeline dialog (#543 Phase 2): every Now Playing style's output sheet (`AppleMusicOutputSheet` / `AudioOutputSheetHost`) ends with an Audio Pipeline row (live `summaryLabel()` subtitle, hidden while the backend publishes no chain and nothing is casting) opening `AudioPipelineDialog` in the `applemusic` package. Presentation is split for testability: `AudioPipelineModel.kt` is a pure builder (inputs snapshot → five stages + signal-integrity verdict, all localized labels injected) unit-tested by `AudioPipelineModelTest`; `AudioPipelineDialog.kt` only collects `SharedViewModel`/`DataStoreManager` state while composed, maps stage icons (incl. generated `SimpIcons.Memory`), and runs BitChord's draw-phase signal pulse (graphics-layer isolated, reduced-motion gated via `rememberIsReducedMotionEnabled()`) behind its frosted `AudioPopupCard` (14dp, 320dp wide, `SurfaceDarkColors` container at 0.88 alpha on live-blur surfaces — no Haze source through the player backdrops). Cast collapses the model to Track Info + Cast Output; the verdict names the first sample-altering stage in chain order and only claims "within app" exactness, since the mixer behind the AudioTrack is unobservable.
- Apple Music transport motion set (#538 P1, kang from BitChord; `PlayerBottomSheet` mini↔main morph untouched): `ExpandedPlayPauseMotion` (spring shrink+blur play/pause handoff with press circle, velocity carried across reversals, snap when hidden/reduced-motion) on the main transport, `PlayerSkipMotion` 600ms skip conveyor with tap coalescing and the shared draw-only press circle, shared `PlayerPlayPauseMotion` contour morph behind `PlayPauseButton` for mini/Spotify/M3E callers, `artScale` pause-shrink (1.0/0.86) on the current Apple artwork page only, and pager-following `SlidingSongInfo` driven from `artworkPagerState` in the draw phase (`NowPlayingScreen`'s settledPage latch remains the sole track-change dispatch). All motion is gated on foreground + reduce-motion; native blur in the expanded handoff is API 31+ only (scale/alpha carry below, pre-blurred fallback tracked in #538 P4). Pure pose/geometry/mapping covered by `PlayerTransportMotionTest` and `SlidingSongInfoTest`.
- Main-player quality badge + lyrics caption/anchor parity (#551, BitChord kang): the Apple Music slot between the timestamps is now tiered — breathing "Upgrading quality" (1f \u2194 0.4f, 900 ms, graphicsLayer ModulateAlpha, still under reduced motion) while `StreamRepository.racingVideoIds` (0006 patch) holds the current track, "High quality" + 13.dp headphones at >= 256 kbps, and an empty fixed-height slot below that; raw kbps/kHz stay in the Audio Pipeline dialog and the MiniPlayer capsule keeps its raw label. `LyricsByCaption` no longer renders on any style's MAIN view (all five) — provider attribution lives only in lyrics mode (fullscreen footer, Expressive Cards footer, Apple lyrics provider line) and is start-aligned to the lyrics gutter. `LyricsView` gained BitChord's host `centerFocus` anchor: the phone player's full-page lyrics anchor at the top (30.dp Classic breath, 0.8-viewport bottom runway), the fullscreen page centers (true), and the Apple renderer still anchors near the top; the cached-row source fallback (`deriveExtractSource` in `SharedViewModel`) ends `Source: Unknown` on cached serves.
- Saavn-first resolving data source (#557, `patches/core/0008/0009-*.patch`): the `ResolvingDataSource` in `Media3ServiceModule` resolves cached audio tracks Saavn-first at track start — complete `saavn:`-key hits and live Saavn rows serve at 0 ms, a warm YouTube hit joins the upgrade race within the 1200 ms blocking budget (kept-YouTube falls through to the legacy serve), and a per-session provider pin (`SaavnSessionPins`, written only at track start / cold resume) forbids mid-track provider flips; `downloadCache` stays exempt and toggle-off is the byte-identical legacy flow. `CrossfadeExoPlayerAdapter` debounces (1.5s) a next-item upgrade prefetch on every precache trigger (re-armed at remaining <60s for >45 min tracks), and cache-delete paths (`CacheRepositoryImpl`, download completion) clear both namespaces. Covered by `SaavnSessionPinsTest` (plus S12's upgrade suites). Scrollable styles gate their `verticalScroll` on `!isSheetCollapsed`, never on `isSettledExpanded` — settled-expanded flips false the moment a collapse drag sets `isDragging`, which disabled the Spotify/M3Expressive scrollers mid-gesture and starved the nested-scroll connection, so swipe-down never collapsed those styles while the unscrolled Apple Music page worked (#557 follow-up, pinned by `PlayerSheetStateTest`).
- PlayerChrome adaptive blending (#558, BitChord kang): the Apple Music page now provides `LocalPlayerChrome`/`LocalChromeSoftened` (`AppleMusicPlayerChrome.kt`, verbatim `drawWithCache` Plus/ColorDodge port with the API<29 additive fallback) around the view Crossfade + grabber — off over a video backdrop, softened over the mesh page. Grabber, title/artist (main + compact), timestamps, quality badge, seek/volume bars + speakers, dock buttons, capsule, and the lyrics footer take their hue from the backdrop pixels (neutral-grey dodge inks at ~2.5×–4.2×, 0.12 Plus floor over black sleeves) instead of flat alpha white; primary title/active-lyric white is unchanged, and with chrome off every surface reproduces its previous colour. `LyricsByCaption` adopts `chromeWhite` only under an active provider (other styles keep the theme variant colour). Transport-row glyphs deliberately stay plain (primary controls, not secondary chrome). Pure ink/alpha math is pinned by `AppleMusicPlayerChromeTest`; the blend itself is draw-phase and needs device verification.

## Interfaces

- Transport/queue commands → adapter → ExoPlayer → AudioProcessor chain → AudioTrack.

## Decisions and specs

- Spec: [13_playback_dataplane.md](../architecture/engines/13_playback_dataplane.md)
- Spec: [11_playback_ui.md](../architecture/engines/11_playback_ui.md)

## Known limits / debt

- Attention/focus interactions were a historical defect class; see the Phase-1 audit.

## Refinement backlog

- Add an attention-matrix test and an explicit limiter stage to the processor chain.

<!-- doc-verified-against: 96acb7add725fe436c985c058dd3080b521347bf -->
