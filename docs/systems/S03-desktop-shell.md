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
- Shared Compose navigation, motion, and reactive chrome use `:streamify-navigation` (S25, [ADR-016](../adr/ADR-016-streamify-navigation-module.md)), with `LocalFallbackBackHandler` bridging `DesktopBackHandlerRegistry`.
- `DesktopApp` loads `networkCoreModule` and derives Coil's `OkHttpNetworkFetcherFactory` client from `SharedOkHttpProvider.newDerivedClient()` so image loading shares the root `OkHttpClient` `ConnectionPool` and `Dispatcher`.

## Interfaces

- Desktop app → S07 libmpv adapter → OS audio device.

## Decisions and specs

- Spec: [MULTIPLATFORM_PLAN_27_10.MD](../architecture/MULTIPLATFORM_PLAN_27_10.MD)

## Known limits / debt

- Desktop device hotplug/sleep handling has known gaps in the Phase-1 audit (historical).

## Refinement backlog

- Add a single runbook for installer troubleshooting.

<!-- doc-verified-against: 69eece553658f5623036dea1e39c5863368c05a4 -->
