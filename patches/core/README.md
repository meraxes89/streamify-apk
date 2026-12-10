# `patches/core/` — ordered patch series for the `core` submodule

Streamify diverges from upstream `maxrave-dev/core` through a numbered,
append-only patch series instead of editing `core/` directly (the submodule
pin never moves as part of a patch change). Patches apply in filename order
to a pristine checkout of the pinned submodule commit:

- Pinned base: `8413a257cbe45d102a9f101f2760e35b549e4d9e` (`core (heads/multiplatform)`)
- Decision record: [ADR-023](../../docs/adr/ADR-023-core-patch-series-jiosaavn.md)

## Applying

CI (all shards) and local builds apply every patch in sorted order:

```bash
for p in patches/core/*.patch; do
  git -C core apply --ignore-space-change --ignore-whitespace "../$p"
done
```

## Adding or regenerating a patch

1. Start from a clean `core/` at the pinned commit with the existing series
   applied (loop above), then make the `core/` edits. Never commit the
   submodule working tree or move the pin.
2. Capture the new change as the next numbered file, applying
   `add`/`-A` explicitly so new files are included:

   ```bash
   git -C core add -A
   git -C core diff --cached > patches/core/NNNN-<slug>.patch
   ```

3. Restore `core/` to pristine (`git -C core reset --hard HEAD`, plus
   `git -C core clean -fd` for generated untracked files) and verify the
   whole series with `git apply --check` in order on the pristine tree.
4. Append one inventory row below in the same commit. Numbers are
   append-only: never renumber or reorder shipped patches, since order is
   part of each patch's context.

## Patch inventory

| Patch | Purpose | Affected `core/` modules/files | Removal / upstream status |
|---|---|---|---|
| `0001-base-core.patch` | Baseline Streamify divergence from upstream core — the pre-#541 monolithic `core.patch`, moved verbatim (byte-identical) when the series was adopted | `common` (Config, playback telemetry), `data` (DataStore, Room DAOs/datasources, sync engine, DI, media handlers, `defaultNowPlayingStyle` expect/actuals), `domain` (DataStoreManager, repository interfaces), `media/media3` (extractors, crossfade, audio processors, download service), `media/media-jvm` (MPV adapter), `service/kotlinYtmusicScraper` (extractors/ciphers), `service/discord`, `service/ktorExt` — 70 files | Active. Retire hunks individually only when an upstream sync absorbs them; the file itself is removed (and the series renumbered in a dedicated commit) only when the submodule pin is rebuilt |
| `0002-jiosaavn-stream-provider.patch` | JioSaavn 320 kbps AAC provider (#541): catalogue client + pure-Kotlin DES + collision-guarded matcher subset in `service/kotlinYtmusicScraper`, `resolveJioSaavnStream`/`recordExtractSource` on `YouTube`, default-on `jioSaavnEnabled` preference, `JioSaavnPolicy` gate/win rules, `getStream` race-and-fallback hook + JioSaavn `NewFormatEntity` insert, `saavncdn` 403 bypass, bulk format expiry (`deleteAllNewFormats`/`invalidateAllFormats`), unit tests | `service/kotlinYtmusicScraper` (`jiosaavn/DesCipher.kt`, `jiosaavn/JioSaavnMatcher.kt`, `jiosaavn/JioSaavnService.kt`, `YouTube.kt` + 4 `commonTest` suites), `data` (`JioSaavnPolicy.kt`, `StreamRepositoryImpl.kt`, `DataStoreManagerImpl.kt`, `DatabaseDao.kt`, `LocalDataSource.kt` + `JioSaavnPolicyTest`), `domain` (`DataStoreManager.kt`, `StreamRepository.kt`) — 16 files | Active. Removal = series rebuild without this file plus reverting the Settings toggle that reads the preference (Phase 3) |
| `0003-audio-pipeline-telemetry.patch` | Live signal-chain telemetry (#543 Phase 1): `AudioPipelineInfo` + pure-Kotlin `AudioPipelineCollector` in `domain` (per-player holders, promotion republishes recorded facts, device/Bluetooth facts merged route-globally), default-null `audioPipeline` on `MediaPlayerInterface`, device capability fields on `AudioOutput`, `AnalyticsListener` capture (`onAudioInputFormatChanged`/`onAudioDecoderInitialized`/`onAudioTrackInitialized`) in `CrossfadeExoPlayerAdapter.createExoPlayerInstance` with republish at every promotion site and unpublish on Cast, `AudioOutputRouter` active-device + capabilities + system mixer rate, API 33+ `BluetoothCodecTracker` (typed `BluetoothCodecStatus`, permission-free degradation to system-managed), unit tests | `domain` (`AudioPipelineInfo.kt`, `AudioPipelineCollector.kt`, `AudioOutput.kt`, `MediaPlayerInterface.kt` + `AudioPipelineCollectorTest`), `media/media3` (`CrossfadeExoPlayerAdapter.kt`, `AudioOutputRouter.kt`, `BluetoothCodecTracker.kt` + `BluetoothCodecMappingTest`) — 9 files | Active. Removal = series rebuild without this file; the default-null flow makes removal invisible to every other backend, and the composeApp Audio Pipeline dialog (Phase 2) goes with it |
| `0004-float32-precision-dsp.patch` | Float32 internal DSP via in-chain bridges (#547 Phases 1–2): `Float32HeadBridgeAudioProcessor` (PCM16→Float32 exact decode) and `Float32TailBridgeAudioProcessor` (single re-quantization, TPDF dither only while a DSP-active supplier reports processing) bracket the crossfade chain because `DefaultAudioSink` drops chain processors on its float branch (media3 1.11.1 `configure()`), so the sink deliberately stays PCM16 and float lives inside the chain; EQ/Echo/Reverb/Crossfade/SleepFade dual-mode (PCM16 behavior preserved, float mode unclamped), `EchoKernel` normalized-float core (PCM16 entry point stays bit-identical by power-of-two scaling), EQ sub-block coefficient gliding (settled coefficients unchanged), envelope `PeakLimiter` after VolumeBoost replacing the stateless tanh limiter (0.985 ceiling, instant attack, 80 ms release, parked bypass); adapter wiring + `isAnyDspActive` dither/limiter gate; silence-skipping ordered ahead of the head bridge (media3's processor is PCM16-only — behind the bridge it silently deactivated; Sonic accepts float and stays put); unit tests | `media/media3` (`Float32HeadBridgeAudioProcessor.kt`, `Float32TailBridgeAudioProcessor.kt`, `EqualizerAudioProcessor.kt`, `EchoKernel.kt`, `EchoAudioProcessor.kt`, `ConvolutionReverbAudioProcessor.kt`, `CrossfadeFilterAudioProcessor.kt`, `SleepFadeAudioProcessor.kt`, `LimiterAudioProcessor.kt`, `CrossfadeExoPlayerAdapter.kt` + `Float32BridgeTest`, `EqualizerFloatTest`, `FloatChainProcessorsTest`, `LimiterAudioProcessorTest`, `EchoAudioProcessorTest`) — 15 files | Active. Removal = series rebuild without this file; processors keep their PCM16 paths, so removal is behavior-identical to pre-#547 apart from EQ glide |
| `0005-float-track-policy.patch` | Float32 AudioTrack routes (#547 Phase 3): pure `AudioOutputPolicy` (built-in speaker never floats; Bluetooth with >16-bit negotiated codec always; USB/wired/HDMI only when the device advertises PCM_FLOAT) evaluated per player build in `CrossfadeExoPlayerAdapter` from the router's active output + `BluetoothCodecTracker` bit depth, switching `Float32TailBridgeAudioProcessor` to Float32 identity so the sink's output provider opens a float track at the pipeline output encoding — decoder input stays PCM16, so the sink never takes its chain-dropping float branch and no custom sink is needed; router refresh at adapter init so pre-connected devices resolve for the first player; unit tests | `media/media3` (`AudioOutputPolicy.kt`, `Float32TailBridgeAudioProcessor.kt`, `CrossfadeExoPlayerAdapter.kt` + `AudioOutputPolicyTest`, `Float32BridgeTest`) — 5 files | Active. Removal = series rebuild without this file; every route falls back to the Phase 1 PCM16 track with float DSP inside |
| `0006-jiosaavn-cache-audit.patch` | JioSaavn cache/source audit (#551): removes the `?: 320` bitrate guess in `StreamRepositoryImpl` (unknown rendition bitrate stays null; the extract-source label claims kbps only when known); exposes `StreamRepository.racingVideoIds` (a settle-on-every-exit in-flight set driving the player's "Upgrading quality" badge); adds the one-time stale-YouTube-cache purge (`DatabaseDao.deleteYouTubeNewFormats` + passthrough, gated by `JioSaavnPolicy.shouldPurgeYouTubeCache` and the `jioSaavnCachePurged` DataStore flag) so pre-JioSaavn rows cannot pin tracks to ~150 kbps streams a cached serve never re-races; unit tests (`JioSaavnPolicyTest` purge gate, `RacingVideoIdsTest`) | `data` (`DatabaseDao.kt`, `LocalDataSource.kt`, `DataStoreManagerImpl.kt`, `StreamRepositoryImpl.kt`, `JioSaavnPolicy.kt` + tests), `domain` (`StreamRepository.kt`, `DataStoreManager.kt`) — 9 files | Active. Removal = series rebuild without this file; JioSaavn rows keep the (now honest) guessed 320 kbps, no racing signal reaches the badge, and stale YouTube rows live out their natural expiry |
| `0007-saavn-cache-upgrade.patch` | Saavn-first cached-track upgrade foundations (#557, phase 1 of 3 — no behavior change yet): pure `JioSaavnUpgradePolicy` gate (Saavn-only vs parallel-race vs skip, split outcome TTLs, premium-bitrate static skip), standalone `saavn_attempt.db` attempt store (Android `SQLiteOpenHelper` actual, in-memory elsewhere) with transient-failure circuit breaker — deliberately no `new_format` schema change; `SingleFlightUpgrades` detached-scope dedupe; `StreamRepository.upgradeCachedFormat`/`prefetchNextUpgrade` (Saavn-only fast path against the warm row's bitrate, parallel path delegating to the shared `getStream` race) with attempt stamping; provider-namespaced cache keys (`SaavnCacheKeys`, `saavn:$mediaId` vs `$mediaId`) and the `jioSaavnCacheUpgradeEnabled` kill-switch preference (default on); unit tests (`JioSaavnUpgradePolicyTest`, `SaavnAttemptStoreTest`, `SingleFlightUpgradesTest`). Resolver integration lands in the next patch on this series | `data` (`repository/JioSaavnUpgradePolicy.kt`, `repository/SaavnAttemptStore.kt` + android/jvm/ios actuals, `repository/SingleFlightUpgrades.kt`, `repository/StreamRepositoryImpl.kt`, `dataStore/DataStoreManagerImpl.kt` + 3 `jvmTest` suites), `domain` (`repository/SaavnUpgrade.kt`, `repository/StreamRepository.kt`, `manager/DataStoreManager.kt`) — 14 files | Active. Removal = series rebuild without this file plus reverting the wasm fakes that stub the new interfaces; cached tracks keep serving their incumbent streams and the standalone `saavn_attempt.db` is orphaned harmlessly |
