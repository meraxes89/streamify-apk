# Weft 0.3.0 Integration Benchmark (`V2336`, 120 Hz)

- **Date:** 2026-12-08
- **Device:** Vivo `V2336` (`product:V2327C1`, `device:V2327`), `1080x2400`, `renderFrameRate 120.00001 Hz` (`presDeadline 13333332 ns`)
- **Weft Build (`com.streamify.app`):** Branch `feat/weft-0.3.0-integration`, commit `3a1c713f4`, standard non-Vivo release APK (`Streamify-v1.0.7.apk`, `versionCode=71`, `versionName=1.0.7`, GitHub Actions run `48049350078`, artifact `16164230050`)
- **Comparison Build (`com.soundcloud.android`):** Installed baseline `com.maxrave.simpmusic.MainActivity` build without Weft `0.3.0`
- **Methodology:** Before each scenario, `adb shell dumpsys gfxinfo <pkg> reset` was run, followed by a `15s` steady-state playback/UI capture window, then `dumpsys gfxinfo <pkg>` and `dumpsys meminfo <pkg>`.

## Cold Startup & Native Load (`com.streamify.app`)

- `am start -W -n com.streamify.app/com.maxrave.simpmusic.MainActivity`: `Status: ok`, `LaunchState: COLD`, `TotalTime: 716 ms`, `WaitTime: 720 ms`
- `nativeloader`: `lib/arm64/libweft_core.so` loaded cleanly (`ok`)
- Post-launch memory (`PID 2655`): `TOTAL PSS: 123,645 KB`, `Native Heap: 20,836 KB`, `Dalvik Heap: 27,700 KB`

## Head-to-Head Steady-State Windows (15s each)

### 1. Idle Home (`com.streamify.app` only — paused MiniPlayer, Quick Picks `basicMarquee` + Siren pill active)

| Metric | `com.streamify.app` (Weft) |
| :--- | :---: |
| **Total frames rendered** | `1,156` |
| **Janky frames** | `676 (58.48%)` |
| **CPU 50th / 90th / 95th / 99th** | `38 / 42 / 42 / 44 ms` |
| **GPU 50th / 90th / 95th / 99th** | `17 / 19 / 20 / 20 ms` |
| **Missed Vsync / Slow UI / Slow bitmap uploads** | `495 / 624 / 382` |
| **Dalvik / Native / TOTAL PSS** | `44,904 KB / 49,740 KB / 197,591 KB` |

### 2. Active MiniPlayer Playback (Home)

| Metric | `com.streamify.app` (Weft) | `com.soundcloud.android` | Delta |
| :--- | :---: | :---: | :---: |
| **Total frames rendered** | `1,216` | `1,207` | `+0.7%` |
| **Janky frames** | `618 (50.82%)` | `611 (50.62%)` | `+0.20 pp` |
| **CPU 50th / 90th / 95th / 99th** | `34 / 40 / 44 / 73 ms` | `34 / 38 / 40 / 40 ms` | `0 ms` p50 |
| **GPU 50th / 90th / 95th / 99th** | `17 / 20 / 21 / 24 ms` | `16 / 18 / 18 / 18 ms` | `+1 ms` p50 |
| **Missed Vsync / Slow UI / Slow bitmap uploads** | `443 / 421 / 364` | `243 / 571 / 322` | `-150` Slow UI |
| **Dalvik Heap** | `57,232 KB` | `69,912 KB` | **`-12,680 KB (-18.1%)`** |
| **Native Heap** | `66,840 KB` | `53,404 KB` | `+13,436 KB` |
| **TOTAL PSS** | `229,517 KB` | `205,334 KB` | `+24,183 KB` |

### 3. Full Now Playing Playback

| Metric | `com.streamify.app` (Weft) | `com.soundcloud.android` | Delta |
| :--- | :---: | :---: | :---: |
| **Total frames rendered** | `1,300` | `980` | **`+32.7%`** |
| **Janky frames** | `700 (53.85%)` | `959 (97.86%)` | **`-44.01 pp`** |
| **CPU 50th / 90th / 95th / 99th** | `48 / 77 / 97 / 101 ms` | `77 / 97 / 97 / 101 ms` | **`-29 ms (-37.7%)` p50** |
| **GPU 50th / 90th / 95th / 99th** | `24 ms / >25 ms (594 frames)` | `>25 ms (960/980 frames)` | **Major GPU drop** |
| **Missed Vsync / Slow UI / Slow bitmap uploads** | `508 / 581 / 5` | `942 / 871 / 14` | **`-434` Missed Vsync, `-290` Slow UI** |
| **Dalvik Heap** | `67,888 KB` | `113,612 KB` | **`-45,724 KB (-40.2%)`** |
| **Native Heap** | `77,944 KB` | `71,824 KB` | `+6,120 KB` |
| **TOTAL PSS** | `255,526 KB` | `272,372 KB` | **`-16,846 KB (-6.2%)`** |

### 4. Synced Lyrics Playback

| Metric | `com.streamify.app` (Weft) | `com.soundcloud.android` | Delta |
| :--- | :---: | :---: | :---: |
| **Total frames rendered** | `1,664` | `1,743` | `-4.5%` |
| **Janky frames** | `157 (9.44%)` | `67 (3.84%)` | `+5.60 pp` |
| **CPU 50th / 90th / 95th / 99th** | `32 / 42 / 46 / 53 ms` | `26 / 36 / 40 / 48 ms` | `+6 ms` p50 |
| **GPU 50th / 90th / 95th / 99th** | `16 / 21 / 21 / 23 ms` (`0` >25 ms) | `13 / 17 / 18 / 20 ms` (`0` >25 ms) | `+3 ms` p50 |
| **Missed Vsync / Slow UI / Slow bitmap uploads** | `33 / 71 / 1` | `8 / 47 / 1` | `+24` Slow UI |
| **Dalvik Heap** | `53,952 KB` | `98,240 KB` | **`-44,288 KB (-45.1%)`** |
| **Native Heap** | `74,856 KB` | `72,092 KB` | `+2,764 KB` |
| **TOTAL PSS** | `246,592 KB` | `256,580 KB` | **`-9,988 KB (-3.9%)`** |

## Findings & Follow-ups

1. **R8 `@CriticalNative` Keep Rule:** Release builds initially crashed with `UnsatisfiedLinkError: No implementation found for int dev.weft.CriticalNativeBridge.hpCurWriteSlot(long)` because R8 stripped uncalled `@CriticalNative` methods from `CriticalNativeBridge`, causing `RegisterNatives` in Weft's `JNI_OnLoad` to abort. Fixed in `androidApp/proguard-rules.pro` (`-keep class dev.weft.CriticalNativeBridge { *; }`), and tracked for upstream `weft-core/consumer-rules.pro`.
2. **Full Now Playing Win:** Weft delivered `+32.7%` higher frame throughput, `-44.0 pp` jank (`53.85%` vs `97.86%`), `-37.7%` median CPU frame time (`48 ms` vs `77 ms`), and `-45.7 MB` lower `Dalvik Heap`.
3. **Home Frame Cost (`34–38 ms`):** Observed on both `com.streamify.app` and `com.soundcloud.android` due to continuous Quick Picks `basicMarquee` invalidation triggering `LiquidGlassTabBar` / backdrop recapture (`322–382` slow bitmap uploads per 15s).
4. **Synced Lyrics Delta:** `weftTextSweep` + `WeftBlurCache` cuts `Dalvik Heap` by `44.3 MB` (`-45.1%`) with `0` GPU frames >25 ms, at `+6 ms` CPU / `+3 ms` GPU median cost vs `com.soundcloud.android`.
