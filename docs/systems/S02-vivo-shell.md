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
- Shared Compose navigation, motion, reactive chrome, and predictive back use `:streamify-navigation` (S24, [ADR-012](../adr/ADR-012-streamify-navigation-module.md)) via `AppScreenPolicies`.

## Interfaces

- Store build → S20 update resolver → signed artifact.

## Decisions and specs

- Decision: [ADR-005-vivo-package-identity-and-oauth-resolution](../adr/ADR-005-vivo-package-identity-and-oauth-resolution.md)

## Known limits / debt

- Store-specific QA is manual and not in the deep matrix.

## Refinement backlog

- Document the Vivo release checklist in one place.

<!-- doc-verified-against: 358012400edeb418f4cdcda0da281139abc10650 -->
