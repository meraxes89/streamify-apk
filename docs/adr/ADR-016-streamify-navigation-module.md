---
id: ADR-016
title: Reusable :streamify-navigation KMP module with pair-based motion and stable NavHost identity
status: Accepted
date: 2026-11-30
supersedes: ADR-010
verified: 134964b0d1f8b5f952aade95452c3758e83fb60b
---

# ADR-016: Reusable `:streamify-navigation` KMP module

* Supersedes: [ADR-010](ADR-010-kmp-spatial-navigation-architecture.md)
* Implements: [RFC-006](../rfc/RFC-006-kmp-navigation-module.md) (tracking issue #355)

## Context

The in-app `enableSpatialNavigation` beta (`ADR-010`, removed in PR #417) suffered from `NavHost` back-stack loss when toggling the Settings flag, target-only pop transitions, and a split navigation surface inside `composeApp`.

## Decision

1. **Extract navigation mechanism into `:streamify-navigation` (`S25`)** at `streamify-modules/navigation/` targeting `android`, `jvm`, `wasmJs`, `iosArm64`, and `iosSimulatorArm64` with `compose.compiler` and `navigation-compose 2.9.2`.
2. **Enforce stable `NavHost` graph identity**: `StreamifyNavHost` evaluates `PolicyResolver` only inside NavHost-level transition lambdas (`enterTransition`/`exitTransition`/`popEnterTransition`/`popExitTransition`) and never inside `NavGraphBuilder`.
3. **Use pair-based `MotionResolver.resolve(initial, target, pop)`**: push transitions use the target destination's `MotionKind`; pop transitions mirror the outgoing (`initial`) destination's `MotionKind` using Felicity's 500 ms `DecelerateInterpolator(3f)` curve and 25% `SharedAxisX` drift.
4. **Derive chrome reactively**: `App.kt` reads `rememberChromePolicy(navController, AppScreenPolicies.resolver)` instead of threading imperative `hideNavBar`/`showNavBar` callbacks through graphs and screens.
5. **No DataStore toggle**: remove the feature-flag split permanently; capability gating (`NavigationCapability`) takes explicit `reduceMotion` and `tier4SoftwareRasterizer` inputs.

## Consequences

- `composeApp` owns only `@Serializable` routes, `AppScreenPolicies` (28 destinations), `ForceDarkContent` wrapping, and layout consumption.
- All 7 chrome-callback screens (`WrappedScreen`, `FullscreenPlayer`, and the 5 login screens) no longer carry imperative bar-visibility callbacks.
- `LocalFallbackBackHandler` bridges non-Android `PlatformBackHandler` implementations into `:streamify-navigation` without duplicating platform back registries.

## Compliance

- Enforced by `MotionAndPolicyTest` (`:streamify-navigation` `commonTest`) and `AppScreenPoliciesTest` (`:composeApp` `commonTest`).
