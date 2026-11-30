# Streamify Navigation (`:streamify-navigation`)

A Kotlin Multiplatform (`android`, `jvm`, `wasmJs`, `iosArm64`, `iosSimulatorArm64`) navigation, spatial motion, reactive chrome, shared-element scope, and predictive-back library for Compose Multiplatform.

---

## Boundary

`:streamify-navigation` owns **mechanism**, never app routes:
- **Module owns:** `MotionKind`, `ChromePolicy`, `ScreenPolicy`, `PolicyResolver`, `MotionResolver`, `StreamifyNavHost`, `rememberChromePolicy`, `StreamifySharedTransitionLayout`, `streamifyComposable`, `HeroKey`, `Modifier.sharedHero`, `NavigationCapability`, `PlatformPredictiveBackHandler`, and `settlePredictiveRelease`.
- **App (`composeApp`) owns:** `@Serializable` destinations, the 5 navigation graphs, the route → `ScreenPolicy` map, `ForceDarkContent` theme wrapping, and layout consumption of `ChromePolicy`.

---

## Gradle & Consumption

Registered in `settings.gradle.kts` as `:streamify-navigation` and exposed via `api(projects.streamifyNavigation)` in `composeApp/build.gradle.kts`.

---

## Public API (`com.streamify.navigation`)

| Symbol | Purpose |
|---|---|
| `MotionKind` | Transition vocabulary (`SharedAxisX`, `SharedAxisZ`, `Fade`, `SlideVertical`, `None`) |
| `ChromePolicy` | Declarative shell chrome visibility flags (`showNavBar`, `showMiniPlayer`) |
| `ScreenPolicy` | Per-route `motion` + `chrome` pair |
| `PolicyResolver` / `policyResolverOf` | Route-normalized `NavDestination? -> ScreenPolicy` lookup |
| `MotionResolver` / `MotionSpec` | Pair-based `resolve(initial, target, pop)` transition resolution (340 ms cubic-bezier, mirrored pop, 25% SharedAxisX drift, 0.93f/1.04f SharedAxisZ) |
| `NavigationCapability` | Explicit capability gate (`heroesAllowed(reduceMotion, tier4SoftwareRasterizer)`) |
| `StreamifyNavHost` | Single `NavHost` wrapper that never captures `policies` inside `NavGraphBuilder` (stable graph identity) |
| `rememberChromePolicy` | Reactive `State<ChromePolicy>` derived from `currentBackStackEntryAsState()` |
| `StreamifySharedTransitionLayout` | Shell-wide `SharedTransitionLayout` + `LocalSharedTransitionScope` provider |
| `streamifyComposable` | Destination helper providing `LocalNavAnimatedVisibilityScope` and `LocalNavEntranceInfo` without shadowing `NavHost` lambdas |
| `NavEntranceInfo` / `LocalNavEntranceInfo` | Per-entry entrance metadata (`entryId`, `isPop`, `motionKind`, `durationMillis`) for downstream choreography |
| `HeroKey` / `Modifier.sharedHero` | Value-class hero key with explicit `mount` discriminator and safe no-op detach |
| `PlatformPredictiveBackHandler` | `expect`/`actual` predictive back (`PredictiveBackHandler` on Android; Esc/popstate/edge-swipe commit on JVM/Wasm/iOS) |
| `settlePredictiveRelease` | Critically damped spring (`0.95f`, `380f`) release settle for predictive-back overlays |

---

## Testing & Verification

- Pure Kotlin unit tests in `streamify-modules/navigation/src/commonTest/kotlin/com/streamify/navigation/` (`MotionAndPolicyTest.kt`).
- App policy & structural regression tests in `composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/ui/navigation/AppScreenPoliciesTest.kt` and `composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/ui/navigation/NavigationRegressionTest.kt`.
- Per `AGENTS.md`, Gradle builds and tests are not executed locally on Termux; CI verifies all five KMP targets.
