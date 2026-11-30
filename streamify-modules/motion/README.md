# Streamify Motion (`:streamify-motion`)

A Kotlin Multiplatform (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) tactile feedback and serial entrance choreography library for Compose Multiplatform, modelled on Felicity's `decorations` touch and list-entrance primitives.

---

## Boundary

`:streamify-motion` owns **reusable UI motion & tactile primitives**, never app routes or domain state:
- `MotionConfig` / `LocalMotionConfig` / `rememberPlatformMotionConfig` — OS-bound `reduceMotion`, `enableTactileScale`, `enableHaptics`, `enableControlHaptics`, and `enableStaggeredEntrance` switches.
- `MotionCurves` — `DecelerateEasing`, `DecelerateCubicEasing`, `LinearOutSlowInEasing`, and `AccelerateEasing`.
- `FelicityIndication` / `PointerIndication` / `rememberPlatformIndication` — modality-aware `IndicationNodeFactory` (touch sticky ripple on Android/iOS; hover fill + 160 ms press burst on JVM/WasmJs).
- `TactileTier` / `Modifier.tactilePress` — mass-calibrated spring press scale (`Hero 0.89f`, `Icon 0.92f`, `Control 0.95f`, `Surface 0.975f`) without alpha dimming or release holds.
- `StaggeredEntranceHost` / `Modifier.staggeredEnter` — micro-displacement (`14.dp` Y-shift + fade, `260 ms`, `24 ms` stagger capped at index `6`, `350 ms` async-data cutoff).
- `AnimatedIconSwap` — asymmetric fade-out (`100 ms` accelerate) / fade-in (`150 ms` decelerate) for icon/toggle swaps.
- `PlayerMorphMath` / `rememberPlayerMorphState` / `Modifier.swipeUpToExpand` — continuous `0f..1f` MiniPlayer <-> NowPlaying morph math and drag-up expansion.
- `rememberPlatformOverscrollEffect` / `SpringOverscrollEffect` — Desktop/Wasm-only spring overscroll (`I-003`), preserving native Android 12+ stretch and iOS rubber-band.

---

## Testing & Verification

- Pure Kotlin unit tests in `streamify-modules/motion/src/commonTest/kotlin/com/streamify/motion/MotionPrimitivesTest.kt`.
- Per `AGENTS.md`, Gradle builds and tests are not executed locally on Termux; CI verifies all five KMP targets.
