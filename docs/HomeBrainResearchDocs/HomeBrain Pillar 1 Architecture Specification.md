# Architecture Specification — Pillar 1: Signal Semantics, Context Isolation & Baseline Calibration

### Architectural Premise, Root Cause & System Envelope

**Root Cause:** `HomeBrain`'s current pipeline collapses three fundamentally distinct concerns—**immutable behavioral facts**, **situational/personal context decoding**, and **global taste accumulation**—into a single stateless `WeightEvaluator` feeding one flat `TasteModel`. Because situational context drives ~84% of acoustic variance while stable individual traits account for only 9%–24% (Greb et al.), applying hardcoded population thresholds (`18_000L` intro skip, flat `+0.65` lyrics bonus, `AUTOPLAY`-only quarantine) directly onto raw events guarantees systematic misclassification across devices, neurocognitive styles, acoustic spaces, and languages.

**Operating Mode:** **Brownfield Surgical Mode.** Existing v2/v3 persisted logs in `SignalLogPort`, `SegmentedBrainStore` segment layout, pure-KMP `commonMain` dependencies (`stdlib`, `coroutines`, `serialization`), and zero-diff `core/` are **Hard Invariants**. All Pillar 1 capabilities are introduced via additive fact fields, a pure-KMP semantic interpretation layer inserted *between* `SignalLogPort` and `TasteReducer`, and scoped partitions co-located inside `TasteSnapshot`.

#### Canonical Truth vs. Derived State Ownership

| State Artifact | Role | Single Writer / Owner | Reconciliation on Crash / Divergence |
| :--- | :--- | :--- | :--- |
| `signals` segment (`SignalEnvelope` v2/v3/v4) | **Canonical Truth** (append-only, zero weights) | `DefaultHomeBrain` ingestion actor (fed by `PlaybackBrainObserver`) | Immutable WAL; atomic line-append with monotonic sequence ID |
| `TasteSnapshot` (with additive `pillar1State` + `scopedPartitions`) | **Derived Materialized View** (cursor-pinned) | `TasteReducer` (single-writer coroutine) | Drop derived fields and deterministically rebuild from `SignalLogPort` tail (`<= 3_000` signals or 90 days) |
| `ActiveSessionStagingBuffer` (in-memory) | **Ephemeral Staging** (max 64 tracks) | `SessionContextAnalyzer` / `DefaultHomeBrain` | On `SIGKILL`, uncommitted tail remains in `SignalLogPort` and replays on next boot with full session hindsight |
| `PlaybackTrackerState` (in `composeApp/`) | **Ephemeral Capture FSM** | `PlaybackBrainObserver` (Main/Player thread) | Abandoned on crash; partial plays `< 1_500L` dropped by invariant |

#### Quantitative Capacity Envelope & Complexity Budget

- **Hot-path latency:** Signal interpretation (`PersonalBaselineTracker` + `SignalDisambiguator` + `LinguisticDomainResolver`) runs in **$< 0.3\text{ ms}$** per track transition on low-end Android/WasmJS with zero blocking I/O.
- **Memory & Storage footprint:** Pillar 1 derived state adds **$\le 48\text{ KiB}$** serialized JSON inside `TasteSnapshot` (`PersonalBaselineState` ~3 KiB, `ArtistLanguageTable` capped at 2,048 entries ~24 KiB, `ScopedAffinityOverlays` capped at 300 tracks / 150 artists per non-private scope ~21 KiB)—safe well below `wasmJs` `localStorage` 5 MiB ceilings.
- **Co-location decision (No new `SegmentedBrainStore` file):** Pillar 1 derived state is co-located as an additive field inside `TasteSnapshot` under the single `lastSignalCursor` rather than a new `calibration` segment. This eliminates cross-file crash-mid-write split-brain where baselines advance past taste or double-count signals on reboot.
- **What We Are NOT Building (with Upgrade Triggers):**
  - *No on-device ML/NLP/audio-DSP classifier in `commonMain`* — Unicode script histograms + compact token rules + adapter-supplied `LyricsMetadataHint` (leveraging Streamify's existing LRC/LRCLIB layer) cover vocal/language detection at $< 0.1\text{ ms}$. **Upgrade trigger:** if $> 35\%$ of played tracks resolve to `VocalMode.UNKNOWN` across real catalogs.
  - *No raw lyrics text persisted in `SignalLogPort`* — violates privacy/storage bounds; persist only 16-byte structural hints (`firstLyricCueMs`, line density, dominant script).
  - *No separate `calibration` storage segment* — **Upgrade trigger:** serialized `TasteSnapshot` exceeds `512 KiB` on `wasmJs`.
  - *No speaker diarization / multi-user biometric detection* — route isolation + household/kids heuristics resolve $> 90\%$ of contamination; **Upgrade trigger:** explicit multi-profile family switcher in Pillar 4.

---

## 1. Domain Model & `Signal` / `HomeEvent` Extensions

### Frozen-Seam Rules
1. **Facts Only:** Zero weights, penalties, quarantine flags, or interpreted classifications are ever written into `SignalEnvelope` or `SignalLogPort`.
2. **Additive Compatibility (v2/v3 $\to$ v4):** Bump `SIGNAL_SCHEMA_VERSION = 4`. Every new property carries a deterministic default (`null`, `0`, `UNKNOWN`) so v2 and v3 NDJSON records deserialize without migration rewrites.
3. **Unknown-Enum Resilience:** All new enums use a tolerant serializer (`UnknownFallbackEnumSerializer`) that maps unrecognized wire strings to `UNKNOWN` rather than throwing `SerializationException` on downgrade/skew.
4. **Metadata Snapshot at Event Time:** Immutable linguistic/vocal hints and route context are stamped on the `Signal` when emitted, so later catalog edits or lyrics cache evictions never rewrite historical replay semantics.

### 1.1 Additive Enums & Value Facts (`:streamify-home-brain`, `commonMain`)

```kotlin
const val SIGNAL_SCHEMA_VERSION: Int = 4

@Serializable
enum class DeviceFormFactor {
    PHONE, TABLET, DESKTOP, TV, WEB_MOBILE, WEB_DESKTOP, UNKNOWN
}

@Serializable
enum class AcousticSpace {
    PRIVATE_BUBBLE,   // Air/wired/BT headphones, earpiece
    SEMI_PRIVATE,     // Built-in phone/tablet/laptop speaker
    SHARED_ROOM,      // Smart speaker, Cast, TV, external stereo/HDMI
    VEHICLE,          // Car Bluetooth, Android Auto, CarPlay
    UNKNOWN
}

@Serializable
enum class RouteTransitionKind {
    NONE,
    PRIVATE_TO_SHARED,   // Headphones/Semi-private -> SharedRoom/Vehicle
    SHARED_TO_PRIVATE,   // SharedRoom/Vehicle -> Headphones/Semi-private
    WITHIN_SHARED,       // e.g., Speaker -> Car
    WITHIN_PRIVATE,
    UNKNOWN
}

@Serializable
enum class ScriptFamily {
    LATIN, DEVANAGARI, TAMIL, TELUGU, KANNADA, MALAYALAM, BENGALI,
    GURMUKHI, GUJARATI, ARABIC_PERSIAN, HANGUL, KANA_KANJI, HAN,
    CYRILLIC, THAI, GREEK, MIXED, UNKNOWN
}

@Serializable
enum class LyricsAvailabilityStatus {
    SYNCED_PRESENT,
    UNSYNCED_PRESENT,
    INSTRUMENTAL_TAGGED,
    NO_LYRICS_FOUND,
    UNKNOWN
}

/**
 * Compact 16-byte-equivalent immutable metadata fact stamped by composeApp/
 * from local catalog + cached LRC metadata. Zero lyric text is persisted.
 */
@Serializable
data class TrackSurfaceFacts(
    val titleNormalized: String? = null,            // Truncated <= 96 chars for lexical/script pass
    val artistNormalized: String? = null,           // Truncated <= 64 chars
    val albumNormalized: String? = null,            // Truncated <= 64 chars
    val catalogLanguageIso: String? = null,         // ISO-639-1 if provided by Room/YTM/Amazon
    val lyricsStatus: LyricsAvailabilityStatus = LyricsAvailabilityStatus.UNKNOWN,
    val lyricsDominantScript: ScriptFamily = ScriptFamily.UNKNOWN,
    val firstLyricCueMs: Int? = null,               // First LRC timestamp; enables exact vocal-entry detection
    val lyricLineDensityPerMin: Float? = null,      // Synced lines / durationMin; distinguishes vocal vs sparse
    val playlistTitleHint: String? = null           // Truncated <= 64 chars if started from a named playlist
)

/**
 * Raw, uninterpreted lyrics panel interaction telemetry for a single play instance.
 */
@Serializable
data class LyricsInteractionFact(
    val openCount: Int = 0,
    val totalDwellMs: Long = 0L,
    val maxSingleDwellMs: Long = 0L,
    val firstOpenAtFraction: Float? = null,         // [0f..1f]
    val closedBeforeTrackEnd: Boolean = false,
    val seekBackWhileOpenCount: Int = 0,
    val pauseWhileOpenCount: Int = 0,
    val scrollGestureCount: Int = 0
)

/**
 * Raw route & interaction context captured strictly via monotonic-clock deltas.
 */
@Serializable
data class PlaybackContextFact(
    val formFactor: DeviceFormFactor = DeviceFormFactor.UNKNOWN,
    val acousticSpaceAtStart: AcousticSpace = AcousticSpace.UNKNOWN,
    val acousticSpaceAtEnd: AcousticSpace = AcousticSpace.UNKNOWN,
    val routeTransitionKind: RouteTransitionKind = RouteTransitionKind.NONE,
    val msSinceLastRouteChange: Long? = null,       // Monotonic delta; null if no change within 120s
    val msSinceLastUserUiTouch: Long? = null,       // Monotonic delta since any active app UI interaction
    val sleepTimerActive: Boolean = false,
    val screenInteractiveAtEnd: Boolean? = null,    // Screen on/unlocked hint from platform adapter
    val dayOfWeekIso: Int? = null                   // 1 (Mon) .. 7 (Sun), computed by adapter
)
```

### 1.2 Extensions to `Signal` and `HomeEvent`

**Additive fields on `Signal.PlayFinished` and `Signal.TrackSkipped`** (all default-initialized for v2/v3 backwards compatibility):
- `val playbackContext: PlaybackContextFact? = null`
- `val lyricsInteraction: LyricsInteractionFact? = null`
- `val surfaceFacts: TrackSurfaceFacts? = null`
- `val wasAutoResumedOnRouteConnect: Boolean = false`
- `val consecutiveSameTrackLoopIndex: Int = 0` *(0 = first play, 1 = immediate 2nd back-to-back loop, etc.)*
- `val trackDurationMs: Long? = null` *(if not already present on both variants; required for outro-remaining-ms calculation)*

**Additive `HomeEvent` variants** (ephemeral live triggers into `DefaultHomeBrain`, NOT all persisted as taste signals):

```kotlin
sealed interface HomeEvent {
    // Existing: OutputRouteChanged, TrackStarted, PlayFinished, TrackSkipped, etc.

    /** Fired when the user explicitly toggles or cancels a sleep timer. */
    data class SleepTimerStateChanged(
        val active: Boolean,
        val remainingMs: Long?,
        val timestampMs: Long
    ) : HomeEvent

    /** Fired on route switch with resolved AcousticSpace so read-isolation masks update immediately. */
    data class AcousticSpaceChanged(
        val previousSpace: AcousticSpace,
        val currentSpace: AcousticSpace,
        val transitionKind: RouteTransitionKind,
        val wasAutoResumeTriggered: Boolean,
        val timestampMs: Long
    ) : HomeEvent

    /** Fired on explicit app lifecycle background/idle flush to let staging commit safely. */
    data class SessionBoundaryHint(
        val reason: BoundaryReason, // APP_BACKGROUND, IDLE_TIMEOUT, ROUTE_DISCONNECT, SLEEP_TIMER_FIRED
        val timestampMs: Long
    ) : HomeEvent

    /** Passed once on engine init / locale change; never persisted in SignalLogPort. */
    data class DeviceEnvironmentUpdated(
        val formFactor: DeviceFormFactor,
        val deviceLocalesIso: List<String> // e.g. ["en", "hi"]
    ) : HomeEvent
}
```

### 1.3 Clean Pillar 1 $\to$ Pillars 2/3/4 Output Contracts (Read-Only Seams)

Pillars 2–4 consume **only** these pure contracts and never touch raw heuristics:

```kotlin
enum class SkipSemanticClass {
    SOCIAL_MISMATCH,       // Panic face-saving after Speaker/Car switch
    VOCAL_ENTRY_SHIELD,    // L1 vocals broke cognitive focus shield
    OUTRO_IMPATIENCE,      // Effectively completed track
    WRONG_MOMENT_FAVORITE, // Loved track rejected in wrong situational slot
    GENUINE_AVERSION,      // True negative preference signal
    OFFLINE_INTERRUPTION   // App exit / call / route disconnect (neutral)
}

enum class LyricsSemanticClass {
    NONE,
    BOREDOM_GLANCE,        // Fast close, no scrub -> 0 reward
    LANGUAGE_LEARNING,     // Foreign + scrub/pause/reopen -> learning credit
    SATIATION_DECAY,       // Expanding inter-view gaps -> attenuated reward + satiation hint
    DEEP_RESONANCE         // Sustained dwell / private immersion -> full reward
}

enum class UtilityScope {
    NONE,                  // Normal leisure listening
    SLEEP,                 // Nocturnal / passive endurance / sleep-timer
    FOCUS_WALLPAPER,       // Steady cognitive-shield work audio or single-track work loop
    WORKOUT,               // High-tempo rhythmic pacing (reserved seam; populated if detected)
    HOUSEHOLD_SHARED       // Kids / family room speaker playback
}

enum class QuarantineTier {
    NONE,                  // Full weight into PRIVATE_LEISURE
    SOFT_ATTENUATE,        // Reduced leakage (e.g., 0.15x) into PRIVATE_LEISURE; 1.0x into UtilityScope
    HARD_QUARANTINE        // 0.0x into PRIVATE_LEISURE; 1.0x into UtilityScope / AcousticSpace
}

data class InterpretedSignal(
    val envelopeSeq: Long,
    val rawSignal: Signal,
    val acousticSpace: AcousticSpace,
    val skipClass: SkipSemanticClass?,
    val lyricsClass: LyricsSemanticClass,
    val utilityScope: UtilityScope,
    val quarantineTier: QuarantineTier,
    val trackLinguistic: TrackLinguisticDescriptor,
    val withinPersonSkipZ: Float?,          // Clipped [-3f..+3f] vs personal baseline
    val effectivePrivateTasteWeight: Float, // Ready for TasteReducer -> PRIVATE_LEISURE
    val effectiveScopedWeight: Float,       // Ready for TasteReducer -> scoped overlay
    val eudaimonicImmunityApplied: Boolean,
    val diagnosticsCode: String             // Compact tag for Day-2 forensics
)

data class ContextReadContract(
    val activeSpace: AcousticSpace,
    val activeUtilityScope: UtilityScope,
    val blockPrivateOnlyTracks: Boolean,
    val blockedTrackIdsForSpace: Set<String>,             // Tracks with prior SOCIAL_MISMATCH in this space
    val preferredVocalShield: Boolean,                    // True when active session is in verbal cognitive shield
    val shieldedLinguisticDomains: Set<LinguisticDomain>, // L1 domains to avoid during active shield
    val activeLinguisticCoherence: LinguisticDomain?      // Dominant domain of current session
)
```

---

## 2. Capture-Layer Changes (`PlaybackBrainObserver` / `composeApp`)

`PlaybackBrainObserver.kt` becomes a strict **monotonic-clock fact collector**. It must never compute weights, skip classifications, or utility scores; its sole responsibility is capturing clean, debounced physical telemetry without leaking private session data.

### 2.1 Monotonic Clock & Private-Session Hard Invariants
- **Elapsed durations (`activePlayedMs`, `lyricsDwellMs`, `msSinceLastRouteChange`, `msSinceLastUserUiTouch`)** MUST be computed exclusively from a platform monotonic clock (`kotlin.time.TimeSource.Monotonic` / `elapsedRealtime()`), never `System.currentTimeMillis()`. Wall-clock epoch ms is stamped *only* as `SignalEnvelope.timestampMs` alongside `localHourOfDay` (`0..23`) and `dayOfWeekIso` (`1..7`).
- **Private Session Firewall (`isPrivateSession == true`):** When enabled, `PlaybackBrainObserver` halts all `Signal` emissions, zeroes its in-memory `LyricsSessionTracker` and `consecutiveSameTrackLoopIndex`, and emits zero updates to `PersonalBaselineTracker` or `TasteReducer`. It still tracks `currentAcousticSpace` in memory so exiting private mode does not fabricate a false route transition.

### 2.2 Telemetry State Machine (`PlaybackBrainObserver`)

```text
[IDLE] --(onTrackStarted)--> [ACTIVE_TRACK]
                               |   |-- onLyricsOpened/Closed/Scrolled/SeekBack/Pause -> update LyricsSubFSM
                               |   |-- onOutputRouteChanged (debounced 800ms)        -> update RouteTransitionWindow
                               |   |-- onUserUiTouch()                               -> refresh lastUiTouchMark
                               |   |-- onAudioFocusLost / AppKilled / RouteLost      -> emit ExitReason.SYSTEM_INTERRUPT
                               |
                               +--(played >= 0.75 || naturalEnd)--> emit PlayFinished (if activePlayedMs >= 1_500L)
                               +--(userSkip / next / replace) ----> emit TrackSkipped (if activePlayedMs >= 1_500L OR socialMismatchWindowActive)
```

**Critical Exception to the `< 1_500L` Drop Rule (Social-Mismatch Capture):**
Currently, `PlaybackBrainObserver` drops all sessions `< 1_500L`. However, panic social-mismatch skips over a car stereo or smart speaker frequently fire in **800 ms – 1,400 ms**.
- **Rule:** Lower the skip floor **strictly when** `routeTransitionKind == PRIVATE_TO_SHARED` (or `wasAutoResumedOnRouteConnect == true`) and `msSinceLastRouteChange <= 15_000L` to **`>= 250L`** (rejecting only `< 250L` double-tap bounces). All normal plays retain the `1_500L` floor.

### 2.3 Route-Transition & Auto-Resume Debounce Logic
1. **Route Classification Adapter (`OutputRouteMapper` in `composeApp/`):**
   - `HEADPHONES`, `WIRED_HEADSET`, `BLUETOOTH_A2DP_HEADSET`, `BLE_HEADSET`, `EARPIECE` $\to$ `PRIVATE_BUBBLE`
   - `DEVICE_BUILTIN_SPEAKER` $\to$ `SEMI_PRIVATE`
   - `CAST`, `CHROMECAST`, `AIRPLAY`, `TV`, `HDMI`, `SMART_SPEAKER`, `BLUETOOTH_SPEAKER` $\to$ `SHARED_ROOM`
   - `CAR_BLUETOOTH`, `ANDROID_AUTO`, `CARPLAY` $\to$ `VEHICLE`
   - *Android BT ambiguity note:* Android `AudioDeviceInfo.TYPE_BLUETOOTH_A2DP` does not always distinguish headphones from a car head unit or Bluetooth speaker. Use `BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO` / `AUDIO_VIDEO_LOUDSPEAKER` / `AUDIO_VIDEO_WEARABLE_HEADSET` where permitted without runtime permission escalation, falling back to `AudioDeviceInfo.getProductName()` keyword matching (`car`, `toyota`, `honda`, `jbl`, `sonos`, `echo`, `homepod`, `soundbar`) and finally `PRIVATE_BUBBLE` with a conservative flag. Flag any unverified OEM Bluetooth routing edge cases via `AcousticSpace.UNKNOWN`.
2. **800 ms Route Debounce:** Bluetooth handoffs frequently bounce (`HEADPHONES -> SPEAKER -> CAR` within 300 ms). Debounce `OutputRouteChanged` by **800 ms** before committing `lastRouteChangeMark`, unless playback actively resumes on the new route first.
3. **Auto-Resume Detection (`wasAutoResumedOnRouteConnect`):** Set `true` if `onTrackStarted` or `isPlaying: false -> true` occurs within **3,000 ms** of an `AcousticSpace` change to `VEHICLE`/`SHARED_ROOM` **and** `msSinceLastUserUiTouch > 3_000L` (proving the head unit or OS triggered `MEDIA_PLAY`, not the human tapping Play).

### 2.4 Lyrics Interaction Sub-FSM (Replacing Flat `engagedLyrics`)
Replace the binary `8s` dwell boolean with a zero-allocation `LyricsTracker` attached to the active track:
- **`onLyricsPanelVisible(visible: Boolean)`:**
  - On `false -> true`: increment `openCount`; record `openStartMark = Monotonic.markNow()`; if `firstOpenAtFraction == null`, snapshot `currentPosMs / durationMs`.
  - On `true -> false`: accumulate `delta = openStartMark.elapsedNow().inWholeMilliseconds`; clamp single-segment spikes to `MAX_LYRICS_SEGMENT_MS = durationMs`; update `totalDwellMs += delta`, `maxSingleDwellMs = max(maxSingleDwellMs, delta)`; mark `closedBeforeTrackEnd = true` if track is still playing with `remainingMs > 5_000L`.
  - *App-background guard:* If the app goes to background (`ON_STOP`) or screen turns off while lyrics are open, immediately close the active dwell timer so pocket/lock-screen time never inflates `totalDwellMs`.
- **`onUserSeekBack()` / `onPlaybackPaused()` / `onLyricsManualScroll()`:** If `lyricsPanelVisible == true`, increment `seekBackWhileOpenCount`, `pauseWhileOpenCount`, or `scrollGestureCount` (debounced at `500 ms` per gesture).
- **Backward Compatibility:** Keep legacy boolean `engagedLyrics = (totalDwellMs >= 8_000L && !isBoredomGlanceHint)` only if legacy callers read it; `WeightEvaluator` reads `lyricsInteraction` exclusively when non-null.

### 2.5 Lightweight `TrackSurfaceFacts` Extraction (Zero Network Calls)
At `onTrackStarted` (or lazily when cached lyrics become available before track end), `composeApp/` populates `TrackSurfaceFacts` purely from already-in-memory track metadata + local lyrics cache:
- `firstLyricCueMs`: timestamp of the first non-metadata LRC line (`>= 2_000L` to skip `[00:00.00] Title - Artist` headers, ignoring lines containing only music symbols, `...`, `[Instrumental]`).
- `lyricLineDensityPerMin`: `validLyricLineCount / (durationMs / 60_000f)`.
- `lyricsDominantScript`: single $O(n)$ pass over the first 256 non-whitespace code points of the cached lyrics (in `composeApp/`, calling `:streamify-home-brain`'s pure `ScriptDetector.detect(charSequence)`). The lyrics text itself is immediately discarded.

---

## 3. Pure-KMP Engine Components (`:streamify-home-brain`)

### Component Architecture & Unidirectional Data Flow

```text
SignalEnvelope (immutable fact)
   |
   +---> [1. LinguisticDomainResolver]  --> TrackLinguisticDescriptor (zero-NLP)
   |
   +---> [2. PersonalBaselineTracker]   --> UserBaselineSnapshot (within-person quantiles/EWMA)
   |
   +---> [3. SessionStagingBuffer + UtilityQuarantineClassifier] --> UtilityScope + QuarantineTier
   |
   +---> [4. SignalDisambiguator]       --> SkipSemanticClass + LyricsSemanticClass
   |
   +---> [5. AcousticSpaceIsolator + WeightEvaluator] --> InterpretedSignal (privateWeight, scopedWeight)
   |
   +---> [6. TasteReducer]              --> Atomic TasteSnapshot (privateLeisure + scopedOverlays + pillar1State)
```

Strict boundary law: **Components 1–5 never mutate `TasteModel`**. They produce an immutable `InterpretedSignal` (or batch of `InterpretedSignal`s on session commit), and `TasteReducer` remains the **single writer** of `TasteSnapshot`.

---

### 3.1 `PersonalBaselineTracker` (Within-Person Baselines)

**Problem Solved:** Eliminates universal skip/dwell/session thresholds across mobile vs. desktop, ADHD rapid-browsing vs. comfort-anchoring, and high vs. low lyrics users.

**Data Structures (`@Serializable`, ~3 KiB JSON):**
- **EWMA + Variance Tracker (`DecayedScalarStat`):** Stores `mean: Float`, `variance: Float`, `effectiveN: Float` with exponential decay $\alpha = 0.04$ (effective half-life ~17 observations, preventing stale 6-month habits from locking out current behavior).
- **Fixed Log-Bucket Histogram (`DecayedLogHistogram`):** Because skip latencies, session lengths, and lyrics dwell times are heavily right-skewed (not Gaussian), track 12 fixed exponentially spaced buckets (e.g., for skip latency: `0–2s, 2–4s, 4–7s, 7–12s, 12–20s, 20–35s, 35–60s, 60–90s, 90–140s, 140–210s, 210–300s, 300s+`) with multiplicative decay $\gamma = 0.985$ per event. Supports exact $O(12)$ percentile extraction (`p10`, `p25`, `p35`, `p55`, `p75`) with **zero sorting, zero ring-buffer memory bloat, and zero heap allocations**.
- **Tracked Dimensions (segmented by `FormFactorClass`: `MOBILE` vs `DESKTOP_TABLET` where skip baselines diverge 51.1% vs 40.1%):**
  1. `skipRate` (`DecayedScalarStat`, prior $\mu_0 = 0.45$ mobile / $0.38$ desktop, $\kappa = 20$)
  2. `skipLatencyMs` (`DecayedLogHistogram`, prior $p_{10}=3\text{s}, p_{35}=16\text{s}, p_{50}=28\text{s}$, $\kappa = 15$)
  3. `outroSkipRatio` (`DecayedScalarStat`, prior $\mu_0 = 0.84$, $\kappa = 15$)
  4. `lyricsDwellMs` (`DecayedLogHistogram`, prior $p_{25}=7\text{s}, p_{55}=22\text{s}, p_{75}=45\text{s}$, $\kappa = 10$)
  5. `sessionTrackCount` & `sessionDurationMs` (`DecayedLogHistogram`, prior median $24\text{ min}$, $\kappa = 8$)
  6. `repeatPlayRatio` (`DecayedScalarStat`, prior $\mu_0 = 0.15$, $\kappa = 25$) — detects comfort-anchoring / looping users so normal re-listening is not misread as anomalous.

**Empirical-Bayes Shrinkage Formula:**
$$\hat{\theta}_{\text{user}} = \frac{n_{\text{eff}} \cdot \theta_{\text{obs}} + \kappa \cdot \theta_{\text{prior}}}{n_{\text{eff}} + \kappa}$$
- **Self-Contamination Guard:** Only **non-quarantined** sessions update `skipRate` and `sessionDurationMs`. Overnight sleep marathons or social-mismatch panic skips MUST NOT drag down a user's personal skip-rate baseline or inflate their normal session length.

---

### 3.2 `SignalDisambiguator` (Polysemous Skips & Lyrics)

Pure, deterministic classifier taking `(signal, baseline, sessionWindow, trackPriorAffinity, trackLinguistic, userLinguistic)` and returning `(SkipSemanticClass?, LyricsSemanticClass, withinPersonSkipZ)`.

#### A. Skip Disambiguation Decision Table (Evaluated Strictly in Priority Order)

| Priority | `SkipSemanticClass` | Exact Trigger Predicate | Global Private Taste Multiplier | Scoped / Session Action |
| :--- | :--- | :--- | :--- | :--- |
| **1** | `OFFLINE_INTERRUPTION` | `exitReason in {APP_EXIT, AUDIO_FOCUS_LOSS, ROUTE_DISCONNECT, SYSTEM_STOP}` | `0.0x` (neutral) | No penalty anywhere |
| **2** | `SOCIAL_MISMATCH` | `(routeTransitionKind == PRIVATE_TO_SHARED \|\| wasAutoResumedOnRouteConnect)` AND `msSinceLastRouteChange <= 12_000L` AND `activePlayedMs <= max(4_500L, baseline.skipLatencyP15Ms)` | **`0.0x`** (zero damage to personal love) | Adds `(trackId, acousticSpaceAtEnd)` to `socialCollisionBlocklist` (TTL 180d or until explicitly played on that space) |
| **3** | `OUTRO_IMPATIENCE` | `completionRatio >= max(0.78f, baseline.outroSkipRatio - 0.04f)` OR (`trackDurationMs >= 60_000L && remainingMs <= 20_000L`) | **Positive completion** (`+0.72f` to `+0.85f` $\times$ agency) | Treated as satisfied completion |
| **4** | `VOCAL_ENTRY_SHIELD` | `session.isCognitiveShieldActive` AND `trackLinguistic.isComprehendedVocal(userLinguistic)` AND `inVocalEntryWindow(activePlayedMs, surfaceFacts.firstLyricCueMs)` | **`0.0x`** (do not punish L1 track for breaking reading flow) | Reinforces `session.preferredVocalShield = true` and boosts L1 comprehension confidence for track's language |
| **5** | `WRONG_MOMENT_FAVORITE` | (`trackPriorAffinity >= 0.45f \|\| trackLifetimeCompletions >= 3 \|\| isExplicitlySaved`) AND `activePlayedMs <= baseline.skipLatencyP35Ms` AND `recentBurstCount72h < 6` | **`0.10x`** (minimal permanent decay) | Applies `1.0x` temporary cooldown for current `(session, hourBucket)` |
| **6** | `GENUINE_AVERSION` | Default fallback | **Baseline-calibrated negative** (see formula below) | Full penalty in active scope |

**`inVocalEntryWindow` Exact Logic:**
- If `firstLyricCueMs != null`: `activePlayedMs in (firstLyricCueMs - 1_500L)..(firstLyricCueMs + 10_000L)` (Montecchio section-boundary spike right as vocals enter).
- Fallback when `firstLyricCueMs == null`: `activePlayedMs in 6_000L..38_000L` (standard pop/indie intro-to-verse transition).

**Baseline-Calibrated `GENUINE_AVERSION` Weight Formula:**
Instead of fixed `-0.95 / -0.60 / -0.70`, compute within-person severity:
1. Compute `latencyPercentile = baseline.skipLatencyPercentile(activePlayedMs)` in `[0f, 1f]`. Faster-than-usual skip for *this* user yields higher aversion: `speedFactor = 1.0f - 0.55f * latencyPercentile` (range `[0.45, 1.0]`).
2. Normalize by user's personal baseline skip propensity so a high-skip ADHD/mobile browser (`skipRate = 0.65`) is not over-penalized per skip compared to a rare skipper (`skipRate = 0.15`):
   $$\text{skipCalibration} = \text{clamp}\left(\frac{0.42}{\max(0.15, \text{baseline.skipRate})}, 0.55, 1.45\right)$$
3. `rawWeight = -0.65f * speedFactor * skipCalibration * agencySkipMultiplier`, clamped to `[-1.05f, -0.20f]`.

#### B. Lyrics Disambiguation Rules (Replacing Flat `+0.65`)

| `LyricsSemanticClass` | Exact Trigger Predicate | Taste Bonus | Side-Effect / Downstream Seam |
| :--- | :--- | :--- | :--- |
| `NONE` | `lyricsInteraction == null \|\| openCount == 0` | `0.0f` | Legacy v2/v3 fallback: if `lyricsInteraction == null && legacyEngagedLyrics`, apply conservative `+0.25f` |
| `BOREDOM_GLANCE` | `openCount == 1` AND `totalDwellMs < max(6_000L, baseline.lyricsDwellP25Ms)` AND `closedBeforeTrackEnd` AND `seekBackWhileOpenCount == 0` AND `pauseWhileOpenCount == 0` AND `scrollGestureCount <= 1` | **`0.0f`** | Emits `boredomHint = true` for Pillar 2 satiation tracker (Tsukuda et al.: fast close = boredom) |
| `LANGUAGE_LEARNING` | `userLinguistic.comprehensionOf(trackLinguistic.domain) < 0.55f` AND (`seekBackWhileOpenCount >= 1` \|\| `pauseWhileOpenCount >= 1` \|\| `openCount >= 2` \|\| `totalDwellMs >= baseline.lyricsDwellP65Ms`) | **`+0.35f`** (capped; avoids misreading study scrubs as emotional obsession) | Emits slow comprehension increment (`+0.02`) to `UserLinguisticProfile` |
| `SATIATION_DECAY` | Track has $\ge 2$ prior lyrics views in rolling 14d ring buffer AND inter-view play-index gaps are expanding (`gap_now > 1.5f * gap_prev`) AND `totalDwellMs < 0.7f * prevDwellMs` | **`+0.10f`** | Emits `satiationExpansionHint = true` for Pillar 2 |
| `DEEP_RESONANCE` | `totalDwellMs >= max(15_000L, baseline.lyricsDwellP50Ms)` AND (`!closedBeforeTrackEnd` \|\| `scrollGestureCount >= 2` \|\| `acousticSpace == PRIVATE_BUBBLE`) | **`+0.45f` to `+0.65f`** (scaled by completion ratio) | Contributes to `eudaimonicImmunity` against false utility quarantine |

---

### 3.3 `UtilityQuarantineClassifier` & Deferred Session Staging

**Root Failure Fixed:** The legacy `utilityQuarantinedArtists` rule (`>= 6` plays with `>= 50% AUTOPLAY`) fails on **deliberately started** sleep playlists (including Scarratt et al.'s mainstream-pop sleep clusters), intentional focus playlists/loops, and kids' speaker sessions—because all three begin with `SEARCH` or `PLAYLIST` agency.

#### Architectural Mechanism: `ActiveSessionStagingBuffer` (Hindsight Without Data Loss)
1. Every incoming `SignalEnvelope` is **immediately appended** to `SignalLogPort` (crash-safe canonical truth).
2. Inside `DefaultHomeBrain`, tracks belonging to the currently active session are held in `ActiveSessionStagingBuffer` (bounded to `MAX_STAGED = 64` envelopes; oldest chunk flushes if exceeded while carrying forward the running `SessionUtilityAccumulator`).
3. While staged, plays remain visible to real-time in-session scoring via an ephemeral `ActiveSessionOverlay`.
4. **Commit Triggers:** The staged batch is classified with **full session hindsight** and folded into durable `TasteSnapshot` partitions when:
   - Session ends or inflects (`gap > dynamicHorizon`, `AcousticSpaceChanged`, `SleepTimerStateChanged(fired)`, `APP_BACKGROUND` after 5 min idle), OR
   - On next boot when `TasteReducer` replays the uncommitted cursor tail from `SignalLogPort` (automatically catching overnight sleep sessions terminated by OS kill or battery drain).

#### Multi-Evidence Utility Scoring (Acoustic-Agnostic)

For a session batch $S$ (duration $D_S$, track count $N_S$, skip rate $r_{\text{skip}}$, active UI interaction ratio $r_{\text{ui}} = \frac{\text{tracks with UI touch/seek/lyrics/vol delta}}{N_S}$):

1. **`SLEEP` Utility Score (`pSleep` in `[0, 1]`):**
   - `+0.55` if `sleepTimerActive` on any track in session.
   - `+0.40` if `playlistTitleHint` matches compact sleep lexicon (`sleep`, `bedtime`, `lullaby`, `rain`, `white noise`, `brown noise`, `pink noise`, `insomnia`, `deep rest`, `asmr`).
   - `+0.45` if **Passive Nocturnal Endurance** holds: `N_S >= 5` (or `D_S >= 35 min`) AND $\ge 70\%$ of plays fall in user's nocturnal window (`localHourOfDay in 22..6` or learned sleep hours) AND `r_skip <= 0.05f` AND `r_ui <= 0.08f` (zero lyrics, zero seek-backs, zero volume tweaks after track #1) AND `screenInteractiveAtEnd == false` (when available).
   - *Why this catches Scarratt et al.'s mainstream-pop sleep clusters:* Even if the user deliberately starts a Taylor Swift or Coldplay playlist at 23:40 to distract racing thoughts, 8 consecutive zero-touch, zero-skip, screen-off tracks until 01:30 triggers `pSleep >= 0.70` $\to$ `HARD_QUARANTINE` into `UtilityScope.SLEEP` (`0.0x` into `PRIVATE_LEISURE`).

2. **`FOCUS_WALLPAPER` Utility Score (`pFocus` in `[0, 1]`):**
   - `+0.45` if `playlistTitleHint` matches focus lexicon (`study`, `focus`, `coding`, `deep work`, `lofi`, `lo-fi`, `ambient`, `pomodoro`, `reading`, `concentration`, `brown noise`, `binaural`).
   - `+0.35` if **Cognitive Shield Run**: `N_S >= 4` (or `D_S >= 25 min`) AND $\ge 75\%$ of tracks have `instrumentalProbability >= 0.70f` OR `comprehensionScore < 0.45f` AND `lyricsOpenCount == 0` AND `r_ui <= 0.12f`.
   - `+0.35` if **Single-Track Hyperfocus Work Loop**: `maxConsecutiveSameTrackLoop >= 5` within a single session AND `lyricsOpenCount == 0` AND `seekBackCount == 0` AND `localHourOfDay in 8..20` (honors ADHD/neurodivergent looping without breaking it, while preventing 40 loop plays from hijacking weekend leisure).

3. **`HOUSEHOLD_SHARED` Utility Score (`pHousehold` in `[0, 1]`):**
   - `+0.50` if `acousticSpace == SHARED_ROOM` AND (`playlistTitleHint` or $\ge 50\%$ tracks match kids/nursery lexicon: `nursery`, `rhymes`, `cocomelon`, `lullaby`, `kids`, `toddler`, `baby`, `bedtime story`, `cartoon`, `peppa`, `disney junior`).
   - `+0.35` if `acousticSpace == SHARED_ROOM` AND artist/genre discontinuity (`>= 80%` of session artists have zero prior `PRIVATE_BUBBLE` history AND `N_S >= 4`).

#### Eudaimonic Extreme Re-Listening Immunity Gate (Protecting Conrad et al. Favorites)
Before applying `HARD_QUARANTINE` to any track in `FOCUS_WALLPAPER` or `SLEEP`, compute `eudaimonicImmunity: Boolean`:
- `true` if the track exhibits **Active Aesthetic Agency**:
  - `seekBackCount >= 1` OR `lyricsClass == DEEP_RESONANCE` OR `stableRouteVolumeDeltaDb >= +2.5f` OR explicit `LIKE`/`SAVE`/`ADD_TO_PLAYLIST` in the session, **OR**
  - Track has been **deliberately selected** (`SEARCH` / `LIBRARY` / `ARTIST_PAGE`) across **$\ge 3$ distinct calendar days** on `PRIVATE_BUBBLE` with active session transitions (not overnight passive runs).
- **Effect:** If `eudaimonicImmunity == true`, `FOCUS_WALLPAPER` downgrades from `HARD_QUARANTINE` to `NONE` (with sublinear per-session repeat dampening $\Delta w_k = \frac{w_0}{1 + 0.65 \cdot k}$ for loop index $k$, preventing 20 back-to-back plays in one day from dwarfing 200 other favorite tracks while still honoring deep attachment!). `SLEEP` with `sleepTimerActive` or screen-off passive endurance still quarantines *that specific overnight run* so sleep plays never inflate play counts, without ever revoking existing private affinity.

#### Quarantine Thresholds & Routing
- `pSleep >= 0.65f` $\to$ `UtilityScope.SLEEP`, `HARD_QUARANTINE` (`0.0x` private, `1.0x` `utilityContexts[SLEEP]`).
- `pHousehold >= 0.65f` $\to$ `UtilityScope.HOUSEHOLD_SHARED`, `HARD_QUARANTINE` (`0.0x` private, `1.0x` `utilityContexts[HOUSEHOLD_SHARED]`).
- `pFocus >= 0.65f` (and `!eudaimonicImmunity`) $\to$ `UtilityScope.FOCUS_WALLPAPER`, `SOFT_ATTENUATE` (`0.10x` private, `1.0x` `utilityContexts[FOCUS_WALLPAPER]`; `0.0x` private if single-track loop index $k \ge 3$ or pure noise/ambient lexicon).

---

### 3.4 `AcousticSpaceIsolator` (`OutputRoute` Isolation)

Separates the private "auditory bubble" from public impression-management spaces (`SHARED_ROOM`, `VEHICLE`) using two strict firewalls.

#### A. Write-Side Ingestion Firewall (Asymmetric Leakage Matrix)

| Source `AcousticSpace` | Utility Tier | Write Weight $\to$ `privateLeisure` | Write Weight $\to$ `sharedContexts[space]` | Write Weight $\to$ `utilityContexts[scope]` |
| :--- | :--- | :--- | :--- | :--- |
| `PRIVATE_BUBBLE` | `NONE` | **`1.00x`** | `0.00x` | `0.00x` |
| `SEMI_PRIVATE` | `NONE` | **`0.90x`** | `0.00x` | `0.00x` |
| `VEHICLE` | `NONE` | **`0.20x`** (`0.85x` if track already in `privateLeisure` or explicitly saved/searched by owner) | **`1.00x`** (`VEHICLE`) | `0.00x` |
| `SHARED_ROOM` | `NONE` | **`0.05x`** (`0.60x` if explicitly saved/liked) | **`1.00x`** (`SHARED_ROOM`) | `0.00x` |
| Any Space | `SOFT_ATTENUATE` | **`0.10x`** (`0.0x` for loop $k \ge 3$) | `0.00x` | **`1.00x`** |
| Any Space | `HARD_QUARANTINE` | **`0.00x`** | `0.00x` (unless `HOUSEHOLD_SHARED`) | **`1.00x`** |

#### B. Read-Side Exposure Firewall (`ContextReadContract`)
When `DefaultHomeBrain` observes `AcousticSpaceChanged` to `SHARED_ROOM` or `VEHICLE`:
1. **`privateOnlyTrackGuard`:** Any track meeting **all** of: (a) played $\ge 2$ times exclusively in `PRIVATE_BUBBLE`, (b) `0` completions in `SHARED_ROOM`/`VEHICLE`, and (c) predominantly nocturnal (`>= 65%` plays in `22:00–05:00`) OR explicitly tagged solitary/explicit/high-lyrics-dwell, is marked `privateOnly = true` in `TasteSnapshot` metadata and **excluded** from `SHARED_ROOM`/`VEHICLE` autoplay, auto-resume candidates, and room-ready shelves.
2. **`socialCollisionBlocklist`:** Any track that previously triggered a `SOCIAL_MISMATCH` skip in `SHARED_ROOM` or `VEHICLE` is hard-blocked from that `AcousticSpace` (capped LRU of 200 entries) unless the user manually searches and plays it on that space later.
3. **Room-Ready Fallback Anchor:** When `SHARED_ROOM` or `VEHICLE` has sparse history (`< 10` tracks in `sharedContexts[space]`), `ContextReadContract` permits reading **only** daytime, non-quarantined, non-private-only tracks from `privateLeisure` (preventing 2:00 AM melancholy from ambushing a carpool).

---

### 3.5 `LinguisticDomainResolver` & `UserLinguisticProfile` (Zero-NLP Pure-KMP)

#### A. Linguistic Domain Representation

```kotlin
@Serializable
enum class LinguisticDomain {
    INSTRUMENTAL,     // Purely non-vocal / ambient / noise
    EN, HI, TA, TE, KN, ML, BN, PA, GU, MR, UR, // High-prevalence global + Indic domains
    ES, FR, DE, PT, IT, RU, AR, JA, KO, ZH, TH, TR,
    OTHER_LATIN, OTHER_NON_LATIN, UNKNOWN
}

@Serializable
enum class VocalMode {
    INSTRUMENTAL, SPARSE_VOCAL, FULL_VOCAL, UNKNOWN
}

@Serializable
data class TrackLinguisticDescriptor(
    val domain: LinguisticDomain,
    val domainConfidence: Float,          // [0f..1f]
    val vocalMode: VocalMode,
    val instrumentalProbability: Float,   // [0f..1f]
    val estimatedVerbalLoad: Float        // [0f..1f] relative to THIS user's UserLinguisticProfile
)
```

#### B. 4-Tier Zero-NLP Resolution Cascade (`< 0.1 ms`, Pure `commonMain`)
1. **Vocal vs. Instrumental Score (`instrumentalProbability`):**
   - Start from prior log-odds $L = -1.2$ (most catalog tracks are vocal, $p \approx 0.23$).
   - If `surfaceFacts.lyricsStatus == INSTRUMENTAL_TAGGED`: $L += +4.5$ ($p \approx 0.96$).
   - If `surfaceFacts.lyricsStatus == SYNCED_PRESENT`:
     - `lyricLineDensityPerMin < 3.0f` $\to L += +1.8$; `>= 8.0f` $\to L += -3.0$.
   - If `surfaceFacts.lyricsStatus == NO_LYRICS_FOUND`: $L += +1.1$.
   - Lexical token scan on `titleNormalized`, `albumNormalized`, `playlistTitleHint` (compiled into a flat `HashSet<String>` of ~45 stems: `instrumental`, `lofi`, `lo-fi`, `piano`, `concerto`, `sonata`, `nocturne`, `symphony`, `ambient`, `soundscape`, `white noise`, `brown noise`, `rain`, `bgm`, `score`, `ost`, `karaoke`, `beats`, `type beat`, `acoustic guitar`, `meditation`, `study`): match adds `+2.6` (unless negated by `vocal`, `remix`, `lyrics`, `feat`, `ft.`).
   - Convert via sigmoid $\sigma(L)$ $\to$ `VocalMode`: `>= 0.72` = `INSTRUMENTAL`, `0.38..0.72` = `SPARSE_VOCAL`, `< 0.38` = `FULL_VOCAL`.

2. **Linguistic Domain Cascade (for non-instrumental tracks):**
   - **Tier 1 (Explicit ISO Metadata):** `surfaceFacts.catalogLanguageIso` $\to$ direct map (`confidence = 0.95f`).
   - **Tier 2 (Non-Latin Unicode Script):** Check `surfaceFacts.lyricsDominantScript`, then `ScriptDetector.detect(title + artist)`. Direct 1:1 mapping for unambiguous scripts (`TAMIL -> TA`, `TELUGU -> TE`, `KANNADA -> KN`, `MALAYALAM -> ML`, `GURMUKHI -> PA`, `GUJARATI -> GU`, `BENGALI -> BN`, `HANGUL -> KO`, `KANA_KANJI -> JA`, `HAN -> ZH`, `THAI -> TH`, `DEVANAGARI -> HI` with `MR` refinement if artist prior exists) (`confidence = 0.92f`).
   - **Tier 3 (Romanized Transliteration & Artist Prior — Crucial for Multilingual/Indic Catalogs):**
     - Look up `artistId` in bounded on-device `ArtistLanguageTable` (max 2,048 entries, LRU-evicted, populated whenever *any* track by that artist resolved via Tier 1/2 or lyrics script). If found with `observations >= 2` $\to$ use artist's dominant domain (`confidence = 0.78f`).
     - Otherwise, check a compact curated token/marker list (~60 unambiguous title markers: `bhajan`, `ghazal`, `qawwali`, `sufi`, `bollywood`, `punjabi`, `tollywood`, `kollywood`, `sandalwood`, `anime`, `k-pop`, `reggaeton`, `chanson`, plus high-precision Romanized function-word bigrams like `tum hi`, `tera`, `mera`, `dil `, `ishq`, `pyaar`, `yaar`, `naino`, `kaadhal`, `pranayam` with `confidence = 0.65f`).
   - **Tier 4 (Session Coherence Soft Prior):** If still `UNKNOWN` (or `OTHER_LATIN`), and $\ge 3$ preceding tracks in the active session share domain $D$, assign `D` at low confidence (`0.40f`) for session continuity without writing back to `ArtistLanguageTable`.

#### C. `UserLinguisticProfile` & Verbal Load Formula
Stored inside `pillar1State` (map over at most 16 observed domains, `< 1 KiB`):
- Per domain $d$: `comprehensionScore: Float` (seeded at `0.75f` for `deviceLocalesIso`, `0.15f` otherwise), `focusCompletionRate: Float`, `eveningHeritageShare: Float`.
- **Behavioral Comprehension Updates (Zero Surveys):**
  - `DEEP_RESONANCE` lyrics view without language-learning scrubbing $\to$ `comprehensionScore += 0.06` (capped `0.98`).
  - `VOCAL_ENTRY_SHIELD` skip during focus $\to$ `comprehensionScore += 0.08` (if the vocals broke reading focus, the user's phonological loop decoded them).
  - `LANGUAGE_LEARNING` lyrics scrub $\to$ `comprehensionScore += 0.02` (gradual acquisition; keeps it below L1 fluency until repeated mastery).
  - Consistent completion during `FOCUS_WALLPAPER` sessions while L1 tracks are skipped $\to$ pulls `comprehensionScore` downward toward `0.25` (empirically acting as a foreign cognitive shield).
- **Per-User Verbal Interference Load:**
  $$\text{estimatedVerbalLoad}(t, u) = (1 - \text{instrumentalProb}(t)) \times \left(0.15 + 0.85 \cdot \text{comprehensionScore}_u(\text{domain}(t))\right)$$
  - Pure instrumental: `~0.00–0.10` (maximum cognitive shield).
  - Uncomprehended foreign vocal (`comprehension = 0.15`): `~0.28` (effective cognitive shield with prosody).
  - Comprehended native (L1) vocal (`comprehension = 0.90`): `~0.92` (high phonological-loop interference).
- **Session Linguistic Coherence:** `SessionContextAnalyzer` tracks the rolling mode of `domain` across the last 5 completed non-instrumental tracks. If $\ge 3/5$ share domain $D$ (e.g., evening mother-tongue Hindi/Tamil heritage block vs. daytime English focus block), `ContextReadContract.activeLinguisticCoherence = D` so Pillars 2–4 preserve domain code-switching without jarring cross-language collisions.

---

## 4. Edge Cases, Failure Modes & Migration Strategy

### 4.1 Adversarial Pre-Mortem & Failure-Mode Mitigations

| Failure Mode / Edge Case | Concrete Failure Trace | Architectural Mitigation Baked In |
| :--- | :--- | :--- |
| **Cold Start (Day 1, 0 Signals)** | `PersonalBaselineTracker` has `effectiveN = 0`; division-by-zero or erratic z-scores break `WeightEvaluator`. | Empirical-Bayes shrinkage ($\kappa = 10..25$) smoothly anchors every quantile/rate to population priors (`MOBILE` vs `DESKTOP_TABLET`), transitioning continuously to personal baselines as $n_{\text{eff}}$ grows. `UserLinguisticProfile` seeds `0.75` from `deviceLocalesIso`. |
| **Sparse / Garbage Metadata** | Local MP3s or YouTube uploads titled `"Track 01"` or `"1 Hour Mix"` lack ISO language and synced lyrics. | `TrackLinguisticDescriptor` degrades gracefully to `domain = UNKNOWN`, `firstLyricCueMs = null` (activating the `6s–38s` fallback vocal window), and `UtilityQuarantineClassifier` relies on behavioral interaction silence ($r_{\text{ui}}, r_{\text{skip}}$) rather than requiring metadata tags. |
| **Wall-Clock Skew / DST / Timezone Jumps** | User travels across timezones or OS NTP jumps clock backward by 2 hours; negative elapsed duration corrupts skip latency or session gap. | All durations (`activePlayedMs`, `lyricsDwellMs`, `msSinceLastRouteChange`, `msSinceLastUserUiTouch`) use **monotonic clocks exclusively**. Session gaps use `max(0L, deltaEpochMs)` capped at `24h`; negative epoch jumps trigger an `InvariantTripwire` counter and start a fresh session boundary instead of corrupting durations. |
| **`isPrivateSession` Leakage** | User turns on Private Session for a guilty pleasure or shared device, then turns it off mid-track. | While `isPrivateSession == true`, `PlaybackBrainObserver` emits zero signals and resets `LyricsTracker` + `loopIndex`. Toggling `true -> false` mid-track marks the active track as `taintedPrivate = true` and suppresses emission until the *next* track starts. |
| **Crash Mid-Write (`SIGKILL` / Tab Close)** | App is killed during overnight sleep session or mid-`TasteSnapshot` write. | `SignalLogPort` writes each `SignalEnvelope` immediately on track end (atomic line append). `TasteSnapshot` writes atomically (`temp -> fsync -> rename` on JVM/Android/iOS; single `setItem` key swap on `wasmJs`). Uncommitted session signals replay cleanly from `lastSignalCursor` on next launch. |
| **Multi-Hour Passive Daytime Background (Non-Sleep)** | User leaves a general pop playlist playing quietly in another room all afternoon with zero skips. | `pSleep` requires nocturnal hours or sleep-timer/sleep-lexicon (won't misfire as `SLEEP`); however, if `N_S >= 8 && r_ui == 0f && screenInteractiveAtEnd == false` on `SHARED_ROOM`/`SEMI_PRIVATE`, `UtilityQuarantineClassifier` applies `SOFT_ATTENUATE` (`0.25x` passive background cap) so unattended background audio cannot dominate active favorites. |
| **Bluetooth Headphone Misclassified as `SHARED_ROOM`** | Cheap BT earbuds lack standard CoD bits and get classified as generic speaker, starving `privateLeisure`. | Unknown Bluetooth A2DP devices default to `PRIVATE_BUBBLE` unless product-name heuristics or CoD explicitly confirm `VEHICLE`/`SHARED_ROOM`—biasing false negatives over starving private taste, while still catching panic skips if `wasAutoResumedOnRouteConnect` fires. |
| **Legacy v2/v3 Logs Replay** | Existing users have thousands of v2/v3 signals with `playbackContext == null`, `lyricsInteraction == null`, `surfaceFacts == null`. | Strict additive defaults: `acousticSpace` defaults to `PRIVATE_BUBBLE` (mapping legacy `OutputRoute` field if present in v3!), `lyricsInteraction == null` falls back to conservative `+0.25f` if legacy `engagedLyrics == true`, and `surfaceFacts == null` runs minimal `title`/`artist` fallback if already present on v3 track metadata. |

### 4.2 Expand-and-Contract Migration & Rollback Plan

Every rollout phase is a **two-way door** (instant config kill-switch revert without corrupting `SignalLogPort`), because canonical logs store only immutable facts:

1. **Phase 1 — Expand Schema & Capture (Zero Behavior Change):**
   - Bump `SIGNAL_SCHEMA_VERSION = 4` with additive optional fields (`playbackContext`, `lyricsInteraction`, `surfaceFacts`, `wasAutoResumedOnRouteConnect`, `consecutiveSameTrackLoopIndex`).
   - Ship `PlaybackBrainObserver` monotonic telemetry, route mapper, lyrics sub-FSM, and `LyricsMetadataHint` extraction.
   - Gate `Pillar1InterpretationConfig.enabled = false` (shadow mode). Verify zero v2/v3 deserialization failures and `< 200 bytes` average growth per `SignalEnvelope`.
2. **Phase 2 — Shadow Replay & Parity Verification:**
   - Enable `Pillar1InterpretationConfig.shadowDiagnostics = true`. Compute `InterpretedSignal` alongside legacy `WeightEvaluator` and log divergence counters (how many legacy hard-skips reclassify as `SOCIAL_MISMATCH`/`VOCAL_ENTRY_SHIELD`/`WRONG_MOMENT_FAVORITE`, how many lyrics opens reclassify as `BOREDOM_GLANCE`, how many sessions quarantine as `SLEEP`/`FOCUS_WALLPAPER`).
   - Backfill `pillar1State` idempotently on first boot from the last `<= 3_000` signals (bounded `< 20 ms`).
3. **Phase 3 — Controlled Cutover Behind Feature Flags:**
   - Enable independent kill switches in `HomeBrainConfig.pillar1`:
     - `enablePersonalBaselines: Boolean`
     - `enableSignalDisambiguation: Boolean`
     - `enableUtilityQuarantine: Boolean`
     - `enableAcousticSpaceIsolation: Boolean`
     - `enableLinguisticDomainModel: Boolean`
   - **Rollback Trigger:** Any invariant tripwire firing (`negativeDuration`, `snapshotSize > 256 KiB`, `replayLatencyMs > 100 ms`), or `privateLeisure` starvation (`> 60%` of non-nocturnal private tracks quarantined) $\to$ flip the offending boolean to `false`; on next `TasteSnapshot` rebuild from `SignalLogPort`, legacy weights restore cleanly with zero lost user history.
4. **Phase 4 — Contract (Post-Soak Cleanup):**
   - After 30 days clean soak across Android/JVM/iOS/WasmJS, deprecate legacy boolean `engagedLyrics` write path (keep read field forever for v2/v3 replay compatibility).

### 4.3 Day-2 5-Minute Root-Cause Forensics

Expose a bounded in-memory ring buffer (`Pillar1DiagnosticRing`, last 50 `InterpretedSignal` summaries, zero PII/lyrics text) inspectable via `DefaultHomeBrain.dumpPillar1Diagnostics()`:
- **Per-event fields:** `seq`, `schemaVer`, `formFactor`, `acousticSpace (start->end)`, `routeTransition`, `msSinceRouteChange`, `skipClass`, `lyricsClass`, `utilityScope`, `quarantineTier`, `eudaimonicImmunity`, `domain/vocalMode/verbalLoad`, `privateWeight`, `scopedWeight`, `diagnosticsCode`.
- **Invariant Tripwire Counters:** `clockSkewResets`, `stagingForceFlushes`, `unknownEnumCoercions`, `snapshotRebuildCount`, `socialBlocklistSize`, `serializedPillar1Bytes`.

---

## 5. Verification & Test Plan (`commonTest`)

All tests run deterministically in `:streamify-home-brain:commonTest` using a fake monotonic/epoch clock and synthetic `SignalEnvelope` streams—zero Android/Compose mocks required.

### 5.1 Core Fallacy-Elimination Test Matrix

| Test Suite | Scenario Setup | Exact Falsifiable Pass/Fail Assertion |
| :--- | :--- | :--- |
| **`WithinPersonBaselineTest`** | **User A (ADHD/Mobile browser):** 40 tracks, 65% skip rate, median skip latency `9s`. **User B (Comfort anchor):** 40 tracks, 12% skip rate, median skip latency `28s`. Both skip an unfamiliar track at `12s`. | User A's `GENUINE_AVERSION` penalty is strictly milder (`abs(w_A) <= 0.65 * abs(w_B)`); neither user triggers hardcoded `18_000L` cliffs. Overnight sleep session of 50 zero-skip tracks leaves `baseline.skipRate` unchanged ($\Delta < 0.001$). |
| **`SocialMismatchSkipTest`** | Track $T$ has high `privateLeisure` affinity (`+0.80`). `AcousticSpaceChanged(PRIVATE_BUBBLE -> VEHICLE)` fires, auto-resumes $T$, user skips at `1_100 ms` (`msSinceLastRouteChange = 1_800L`). | Signal is NOT dropped despite `< 1_500L` duration; classified as `SkipSemanticClass.SOCIAL_MISMATCH`; `effectivePrivateTasteWeight == 0.0f`; `privateLeisure[T]` unchanged; `ContextReadContract(VEHICLE).blockedTrackIdsForSpace` contains $T$. |
| **`VocalEntryShieldSkipTest`** | Focus session with 3 completed instrumental tracks (`instrumentalProb > 0.85`). Track 4 is comprehended L1 (`EN`, `firstLyricCueMs = 14_000`). User skips at `17_500 ms`. | Classified as `SkipSemanticClass.VOCAL_ENTRY_SHIELD`; `effectivePrivateTasteWeight == 0.0f`; `ContextReadContract.preferredVocalShield == true`; `EN` in `shieldedLinguisticDomains`; `userLinguistic.comprehensionOf(EN)` increases. |
| **`WrongMomentAndOutroSkipTest`** | (a) Favorite track (`affinity = 0.75`, 8 completions) skipped at `4_000 ms` in a fresh session. (b) Any track skipped at `198_000 ms / 210_000 ms` (`12s` remaining). | (a) `WRONG_MOMENT_FAVORITE`, `abs(effectivePrivateTasteWeight) <= 0.12f` (affinity remains `> 0.60`). (b) `OUTRO_IMPATIENCE`, `effectivePrivateTasteWeight >= +0.70f`. |
| **`LyricsPolysemyTest`** | (a) User opens lyrics for `4s` and closes mid-track with 0 scrubs. (b) Foreign (`JA`, `comprehension = 0.15`) track: opens lyrics twice, 2 seek-backs, 1 pause, `38s` dwell. (c) Private track: opens lyrics `42s`, 3 scrolls, holds to end. | (a) `BOREDOM_GLANCE`, lyrics bonus `== 0.0f`. (b) `LANGUAGE_LEARNING`, bonus in `[0.30f, 0.40f]`, `comprehensionOf(JA)` rises by `+0.02f`. (c) `DEEP_RESONANCE`, bonus `>= +0.45f`. |
| **`ScarrattSleepQuarantineTest`** | User **deliberately searches & plays** a mainstream upbeat pop playlist at `23:30` (`agency = SEARCH`). 12 tracks play consecutively until `00:18` with 0 skips, 0 UI touches, `screenInteractiveAtEnd = false`. | Staging buffer commits full 12-track batch as `UtilityScope.SLEEP` + `HARD_QUARANTINE`; `privateLeisure` receives `0.0f` delta for all 12 tracks (including track #1!); `utilityContexts[SLEEP]` receives full positive weights (`> 0.0f`). |
| **`EudaimonicVsFocusLoopTest`** | (a) **Focus Loop:** User loops an instrumental track 15$\times$ consecutively at `14:00` with 0 lyrics, 0 seek-backs. (b) **Eudaimonic Favorite:** User replays a melancholic track 5$\times$ across 4 distinct days on `PRIVATE_BUBBLE` with `DEEP_RESONANCE` lyrics and `seekBackCount = 2`. | (a) Tagged `FOCUS_WALLPAPER`, loop plays $k \ge 3$ contribute `0.0f` to `privateLeisure` and `1.0x` to `utilityContexts[FOCUS_WALLPAPER]`. (b) `eudaimonicImmunityApplied == true`; track retains full positive trajectory in `privateLeisure` without quarantine. |
| **`AcousticSpaceFirewallTest`** | 10 kids/nursery tracks play to completion on `SHARED_ROOM`; 5 solitary 02:00 AM tracks play on `PRIVATE_BUBBLE`. | Kids tracks write `0.0f` to `privateLeisure` and `1.0x` to `HOUSEHOLD_SHARED`. Switching to `SHARED_ROOM` or `VEHICLE` sets `blockPrivateOnlyTracks = true`, excluding all 5 nocturnal private-only tracks from `ContextReadContract`. |
| **`LinguisticShieldAndCoherenceTest`** | Bilingual user (`deviceLocales = ["en", "hi"]`). Test (a) Devanagari title, (b) Romanized Hindi artist after 2 prior Devanagari tracks, (c) Japanese vocal track (`comprehension = 0.15`), (d) Piano instrumental. | `estimatedVerbalLoad`: Instrumental `< 0.12`, Japanese vocal `< 0.35`, Hindi/English vocal `> 0.75`. Playing 4 Hindi tracks in evening sets `activeLinguisticCoherence == HI`; Romanized track by same artist resolves to `HI` via `ArtistLanguageTable`. |

### 5.2 Resilience, Compatibility & Performance Gates

1. **v2/v3 Legacy Replay Gate:** Deserialize frozen golden fixtures of real v2 and v3 `SignalEnvelope` NDJSON files (`>= 500` records). **Pass:** 0 exceptions, 100% record preservation, deterministic `TasteSnapshot` checksum across repeated runs.
2. **Crash-Mid-Session Hindsight Gate:** Append 10 nocturnal zero-touch tracks to `SignalLogPort`, simulate `SIGKILL` (discard in-memory `DefaultHomeBrain` without calling flush), instantiate fresh `DefaultHomeBrain`, and run boot reconciliation. **Pass:** All 10 tracks fold identically into `UtilityScope.SLEEP` with `0.0f` leakage into `privateLeisure`.
3. **Clock-Skew & Fuzz Gate:** Inject `-3_600_000L` backward epoch jump and `Long.MAX_VALUE` malformed durations into replay stream. **Pass:** Zero `NaN`/`Infinity` weights, zero negative baselines, `clockSkewResets >= 1`.
4. **Private-Session Zero-Leak Gate:** Play 10 tracks with `isPrivateSession = true` (including lyrics opens and skips), toggle off mid-track #11, play track #12 normally. **Pass:** `SignalLogPort` contains **only** track #12; tracks #1–#11 leave zero bytes in `signals`, `baselines`, `ArtistLanguageTable`, or `TasteSnapshot`.
5. **Memory & Serialization Budget Gate:** Replay 10,000 synthetic tracks across 3,000 distinct artists and all 4 `AcousticSpace`s. **Pass:** Serialized `pillar1State` $\le 48\text{ KiB}$, `ArtistLanguageTable.size <= 2_048`, `socialCollisionBlocklist.size <= 200`, and 10,000-signal full replay completes in $< 150\text{ ms}$ on JVM.
<!-- ci-status-refresh -->
