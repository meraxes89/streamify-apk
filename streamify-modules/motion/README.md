# Streamify Motion (`:streamify-motion`)

A Kotlin Multiplatform (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) tactile feedback and serial entrance choreography library for Compose Multiplatform, modelled on Felicity's `decorations` touch and list-entrance primitives.

---

## Boundary

`:streamify-motion` owns **reusable UI motion & tactile primitives**, never app routes or domain state:
- `MotionConfig` / `LocalMotionConfig` — global `reduceMotion`, `enableTactileScale`, `enableHaptics`, and `enableStaggeredEntrance` switches.
- `MotionCurves` — `DecelerateEasing` (`1 - (1 - t)^6`), `DecelerateCubicEasing` (`1 - (1 - t)^3`), `LinearOutSlowInEasing`, and `AccelerateEasing`.
- `FelicityIndication` / `FelicityRippleConfig` — two-stage sticky ripple (`IndicationNodeFactory`) with slow press growth (`850 ms` to `75%` radius, muted → accent blend) and adaptive `360–420 ms` burst + fade on release.
- `Modifier.tactilePress` — GPU-only `graphicsLayer` press-scale + alpha dip with a `50 ms` release hold and optional haptic tick.
- `StaggeredEntranceHost` / `Modifier.staggeredEnter` — serial item-entrance choreography (`0.7f → 1f` scale + fade, `350 ms`, `35 ms` stagger capped at index 10) that skips re-animation on back-pops and scroll-backs.
- `AnimatedIconSwap` — asymmetric fade-out (`100 ms` accelerate) / fade-in (`150 ms` decelerate) for icon/toggle swaps.

---

## Testing & Verification

- Pure Kotlin unit tests in `streamify-modules/motion/src/commonTest/kotlin/com/streamify/motion/MotionPrimitivesTest.kt`.
- Per `AGENTS.md`, Gradle builds and tests are not executed locally on Termux; CI verifies all five KMP targets.
