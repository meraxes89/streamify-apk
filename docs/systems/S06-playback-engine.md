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

## Interfaces

- Transport/queue commands → adapter → ExoPlayer → AudioProcessor chain → AudioTrack.

## Decisions and specs

- Spec: [13_playback_dataplane.md](../architecture/engines/13_playback_dataplane.md)
- Spec: [11_playback_ui.md](../architecture/engines/11_playback_ui.md)

## Known limits / debt

- Attention/focus interactions were a historical defect class; see the Phase-1 audit.

## Refinement backlog

- Add an attention-matrix test and an explicit limiter stage to the processor chain.

<!-- doc-verified-against: e783e76fb931378b6181605e57acd18c7d730632 -->
