---
id: S03
title: Desktop shell
tier: shell
status: active
owner: platform-desktop
sources: [desktopApp/]
tests: [composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/desktop/WindowsMsiIdentityTest.kt]
---

# S03 — Desktop shell

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Compose Desktop entry point, Conveyor packaging, JVM memory tuning and installers.

## Does not own

- Playback internals (S07), UI feature code (composeApp).

## Current truth

- Packaged for Windows/macOS/Linux; installers are built by the release workflow.
- All `AbstractJPackageTask` tasks in `desktopApp/build.gradle.kts` depend on `:composeApp:mpvSetupAll` so `.deb`/`.rpm`/`.msi`/`.dmg` installers stage `mpv-natives/<os>-<arch>` into `appResourcesRootDir`, and `.github/workflows/_ci-desktop.yml` invokes `packageReleaseDistributionForCurrentOS` so CI/release installers run ProGuard shrinking.
- Windows MSI packaging in `desktopApp/build.gradle.kts` reads `streamify.windows.upgradeUuid` (defaulting to release UUID `6b0d69b1-1f6e-4f29-9f6a-9f1f0000004b`) and `streamify.windows.packageVersion` (defaulting to the base `version-name`). Non-release CI builds pass a separate `upgradeUuid` (`a8f3d2c1-4b5e-4f9a-8c1d-9f1f0000004c`) and 3-part `MAJOR.MINOR.BUILD` version (`<major>.<minor>.<10000 + versionCode % 55000>`) so CI MSIs get a distinct `jpackage` `ProductCode` and `UpgradeCode` and install side-by-side with signed releases without Windows Installer error `1638` (#413).

## Interfaces

- Desktop app → S07 libmpv adapter → OS audio device.

## Decisions and specs

- Spec: [MULTIPLATFORM_PLAN_27_10.MD](../architecture/MULTIPLATFORM_PLAN_27_10.MD)

## Current truth additions (RFC-003, #355)

- The shared Compose UI now derives navigation transitions per destination from the `ScreenPolicyRegistry` (`composeApp/.../ui/navigation/ScreenPolicy.kt`), and shell chrome (bottom bar / rail / mini player) reactively from `currentBackStackEntryAsState()` — the imperative `hideNavBar`/`showNavBar` callbacks are gone. All of it is behind the `enableSpatialNavigation` beta toggle (Settings → Appearance), off by default; the single `NavHost` tree is never swapped when the flag flips, so the back stack survives toggling.
- Predictive back runs through `PlatformPredictiveBackHandler` (expect/actual in `composeApp`), with overlays settling linearly on release; hero morphing (`Modifier.sharedHero`) is gated for Tier 4 software rasterizers and reduced motion.

## Known limits / debt

- Desktop device hotplug/sleep handling has known gaps in the Phase-1 audit (historical).

## Refinement backlog

- Add a single runbook for installer troubleshooting.

<!-- doc-verified-against: e4acba39401282f7789799154d1fb2d8d0a796a7 -->
