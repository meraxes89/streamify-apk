---
id: S20
title: Update & announcements
tier: feature
status: active
owner: release
sources: [composeApp/src/commonMain/kotlin/com/maxrave/simpmusic/data/update/, composeApp/src/commonMain/kotlin/com/streamify/announcements/, server-rs/src/platform/bundle_gate.rs]
tests: [composeApp/src/commonTest/kotlin/com/maxrave/simpmusic/data/update/, composeApp/src/commonTest/kotlin/com/streamify/announcements/]
---

# S20 — Update & announcements

> Part of the [subsystem index](../SYSTEMS.md). Documentation rules: [../README.md](../README.md).

## Owns

- Version resolution, signed artifact selection, content-addressed web bundles and governed announcement popups.

## Does not own

- Release pipeline (S23), shell variants (S01/S02).

## Current truth

- Update resolver lives in commonMain with per-platform binary resolvers, opt-in `nightly` channel resolution (`UpdateResolver.resolve(..., includeNightly = true)`), and resumable `PlatformUpdater` (HTTP `Range` + SHA-256 verification; Android uses Ktor `OkHttp` with infinite `requestTimeoutMillis`, immediate `Downloading` state on retry, `.part` preservation on truncated streams, and `StreamifyUpdateDialog` error message + `"Open in browser"` fallback). Equal-`versionCode` checks treat non-recalled builds as `UpToDate` (manual/dev builds ahead of the release commit at the same `versionCode` do not prompt to downgrade; recalls still trigger via `recalledShas`).
- Startup notification/media and unknown-sources install-permission prompts in `App.kt` omit `"Do not show again"` and prompt on every cold start until granted.
- Playback-aware auto-install (`SharedViewModel.scheduleAutoInstallIfEnabled`) defers silent installation until playback stops (`PackageInstaller` `USER_ACTION_NOT_REQUIRED` on Android 12+; atomic AppImage / silent Windows / detached DMG helpers on Desktop), gated by `STREAMIFY_AUTO_INSTALL_UPDATES` and `STREAMIFY_NIGHTLY_UPDATES` toggles in `SettingScreen`.
- 48-hour `UpdateUrgency` escalation (`SOFT` 0–12h, `ACTIVE_5S` 12–36h, `URGENT_10S` 36–48h, `ENFORCED` 48h+ or `isBreaking`).
- Client-side profile-targeted announcements (`TargetingEvaluator` + `UserProfileContext` in `AnnouncementEngine`, fed from `SupabaseClient.currentUser` in `HomeScreen`): supports engagement thresholds (`minPlays`, `maxPlays`, `minListeningHours`), `favoriteGenres`, account age/dormancy (`minAccountAgeDays`, `maxAccountAgeDays`, `minDormantDays`), `channels`, `requireAuthenticated`/`requireAdmin`, privacy-preserving `targetUserHashes` (`SHA-256("<announcementId>:<userId>")`), deterministic `rolloutPercent`, and local placeholder interpolation (`{{display_name}}`, `{{favorite_genre}}`, `{{total_plays}}`, `{{listening_hours}}`, `{{top_track}}`).
- Authenticated 1:1 & segment-targeted announcements (`SupabaseAnnouncementSource` → `public.get_targeted_announcements()` RPC over `public.user_announcements` with `FORCE ROW LEVEL SECURITY`): merged into `AnnouncementEngine` alongside `RemoteAnnouncementSource`, while preserving `RemoteAnnouncementSource`'s Ed25519-signed `popupModalEnabled`, `revokedIds` kill-switch, and `DeepLinkAllowlist` enforcement.
- Sovereign OS notifications (`:streamify-notifications`, `NotificationEvaluator.isAllowedUrl`, `AndroidNotificationDispatcher.buildTapIntent`): `DeepLink` and image URLs in Ed25519-signed `notification.json` accept `simpmusic://...` in-app routes, `streamify://...` legacy/special routes, and any structurally valid `https://...` URL (without a domain whitelist, while still rejecting `http://`, userinfo `@`, `\`, whitespace, IPv6, and invalid ports); Android resolves `ACTION_VIEW` across app and browser targets before pinning an explicit `FLAG_IMMUTABLE` `PendingIntent` (`?: return null`), iOS attaches `userInfo["url"]` for external app-delegate routing, and Desktop has no tap routing yet.

## Interfaces

- Version manifest → resolver → dialog/announcement arbiter → user.

## Decisions and specs

- [RFC-007](../rfc/RFC-007-sovereign-notifications.md) & [ADR-015](../adr/ADR-015-sovereign-notification-architecture.md) — Sovereign zero-Firebase OS notification architecture (`/docs/announcement/notification.json` + `:streamify-notifications`).

## Known limits / debt

- Monotonicity/revocation bugs were fixed historically; keep those tests.

## Refinement backlog

- Signed `version.json` policy (`scripts/sign_version_json.js` + `UpdateResolver.verifyAndCompare`), `UpdateStateHolder` `StateFlow`, non-blank SHA-256 enforcement, manual `force = true` checks, and the online-streaming capability gate (`SharedViewModel.loadMediaItemFromTrack`, preserving offline downloads) are implemented per [RFC-005](../rfc/RFC-005-signed-release-policy-and-gates.md) (#372).
- Document the end-to-end release-to-update chain in one runbook.

<!-- doc-verified-against: 848941160b21328f5cf1f75e1652a4e25b45a96b -->
