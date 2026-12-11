---
id: S03
title: Desktop shell
tier: shell
status: active
owner: platform-desktop
sources: [desktopApp/]
tests: [composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/desktop/WindowsMsiIdentityTest.kt, composeApp/src/jvmTest/kotlin/com/maxrave/simpmusic/utils/ImageLoaderConfigTest.kt]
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
- Coil memory budget (#581): the `setSingletonImageLoaderFactory` builder applies the shared `ImageLoaderConfig.applyCommonImageLoaderBudget` with a 256 MB memory cache (desktop has no tablet Graphics PSS budget, but Coil's 15%-of-max-heap default is unbounded on large-heap JVMs) and the `Precision.INEXACT` loader default, which non-Android `RequestService` honours for requests without explicit precision (explicit `Precision.EXACT` sites such as the artwork seed sample are preserved). Disk cache (512 MB), `NetworkFirstInterceptor` TTL/offline fallback, and `maxBitmapSize` (Coil 4096×4096 default) are unchanged; pinned by `ImageLoaderConfigTest`.

## Interfaces

- Desktop app → S07 libmpv adapter → OS audio device.

## Decisions and specs

- Spec: [MULTIPLATFORM_PLAN_27_10.MD](../architecture/MULTIPLATFORM_PLAN_27_10.MD)

## Known limits / debt

- Desktop device hotplug/sleep handling has known gaps in the Phase-1 audit (historical).

## Refinement backlog

- Add a single runbook for installer troubleshooting.

<!-- doc-verified-against: ac9dd4514cacb9f50145cb88067742ab0b12c53e -->
