---
id: S02
title: Vivo store variant
tier: shell
status: active
owner: platform-android
sources: [vivoAndroidApp/]
tests: []
---

# S02 — Vivo store variant

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Vivo package identity, store-specific manifest and OAuth callback resolution.

## Does not own

- Main Android behaviour (S01); update resolver policy (S20).

## Current truth

- Exists because the Vivo store requires a distinct package identity; see the ADR for the callback decision.
- Origin Island and notification-shade thumbnails rely on `ArtworkEnrichingPlayer` in `SimpleMediaService` (`core.patch`) proactively prefetching opaque `<=512px` JPEG `artworkData` on `delegate` transitions, enriching `getMediaMetadata()`/`getCurrentMediaItem()`/`getMediaItemAt()`, and emitting `onEvents(EVENT_MEDIA_METADATA_CHANGED)` alongside `onMediaMetadataChanged` (with `PlatformMediaController` key diagnostics).
- Shared Compose navigation, motion, reactive chrome, and predictive back use `:streamify-navigation` (S25, [ADR-016](../adr/ADR-016-streamify-navigation-module.md)) via `AppScreenPolicies`.

## Interfaces

- Store build → S20 update resolver → signed artifact.

## Decisions and specs

- Decision: [ADR-005-vivo-package-identity-and-oauth-resolution](../adr/ADR-005-vivo-package-identity-and-oauth-resolution.md)

## Current truth additions (ADR-013, S24)

- Vivo shares `androidApp/src/main/java` (`SimpMusicApplication`) and `composeApp`, so it automatically loads `streamifyGraphicsModule` and `SovereignGraphicsBetaController` (`LocalSovereignGraphicsBeta`, default on; Tier 3 acrylic lane on API 26–30 / Vivo 1712, ADR-013, S24), and `vivoAndroidApp/build.gradle.kts` disables Sentry Gradle `tracingInstrumentation` while retaining `SentryAndroid.init`.
## Known limits / debt

- Store-specific QA is manual and not in the deep matrix.

## Refinement backlog

- Document the Vivo release checklist in one place.

<!-- doc-verified-against: e9524220da185eb8be4e72219c081b957de9c692 -->
