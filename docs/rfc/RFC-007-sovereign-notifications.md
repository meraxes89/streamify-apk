# RFC 007: Sovereign Zero-Firebase Notification Architecture (S20)

**Status**: Proposed. See the [RFC index](README.md) and [ADR-015](../adr/ADR-015-sovereign-notification-architecture.md).  
**RFC ID**: 007  
**Authors**: Streamify Core Engineering  
**Scope**: `docs/announcement/`, `.github/workflows/`, `streamify-modules/notifications/`, `composeApp/` (S20)  
**Target Modules**: `:streamify-notifications` (`streamify-modules/notifications/`), `composeApp`, release/GitOps scripts (zero Firebase / FCM / GMS dependencies)

---

## 1. Problem Statement

Streamify's existing announcement engine (`AnnouncementEngine`, `docs/announcements/manifest.json`) is **pull-only and UI-bound**: it only executes when `HomeScreen` launches in the foreground. Users who have not opened the app do not receive release alerts, security notices, or scheduled drops.

At the same time, Streamify's sovereign architecture prohibits adding Firebase Cloud Messaging (FCM) or proprietary Google Play Services push dependencies, and OS notifications must remain isolated from in-app launch modals (`docs/announcements/manifest.json`).

---

## 2. Constraints & Design Goals

1. **Zero Firebase / Proprietary Push Gateways**: No FCM, GMS, or third-party push SDKs.
2. **Blast-Radius Isolation**: OS notifications live in `/docs/announcement/notification.json`, completely separate from `/docs/announcements/manifest.json` (in-app modals & inbox).
3. **TUF-Lite Cryptographic Integrity**:
   - Never sign in-band JSON fields (avoids canonicalization/forward-compatibility breakage).
   - Sign exact `payloadBase64` UTF-8 bytes inside a minimal envelope with `keyId` rotation support.
   - Enforce monotonic `seq` (`lastAcceptedSeq`) and `manifestExpiresAtEpochMs` against rollback/freeze attacks.
   - Sign locally via CLI or hardware key; GitHub Actions holds **only** public keys.
4. **GitOps Source, Edge CDN Primary**:
   - GitHub (`/docs/announcement/notification.json`) is the source of truth, not the runtime CDN (avoids `raw.githubusercontent.com` CGNAT `429` throttling).
   - GitHub Actions deploys verified artifacts to Cloudflare Pages/R2 (primary) with GitHub Raw/Pages as circuit-broken fallback.
5. **Respectful OS Citizenship**:
   - Adaptive `pollIntervalHours` (12–24h normal, 4h pre-launch) to preserve Android App Standby Buckets.
   - Quiet hours (`defaultQuietHoursLocal`), daily caps, and deterministic per-device jitter (`fnv1a`).
   - Full revocation and remote tray retraction (`revokedIds`).

---

## 3. Envelope & Payload Contract (`/docs/announcement/notification.json`)

```json
{
  "schema": 1,
  "keyId": "notif-2026-primary",
  "sigHex": "<128-char Ed25519 signature over raw UTF-8 bytes of payloadBase64>",
  "payloadBase64": "<base64url of exact notification payload JSON>"
}
```

Decoded payload structure:
- `seq`: Strictly increasing monotonic integer (`Long`).
- `issuedAtEpochMs`, `manifestExpiresAtEpochMs`: Freshness & freeze-protection bounds.
- `notificationsEnabled`: Master OS notification kill-switch.
- `pollIntervalHours`: Manifest-controlled cadence (clamped client-side to `4..72`).
- `revokedIds`: Cancels pending scheduled jobs and retracts already-posted tray notifications.
- `governance`: `maxNotificationsPerDay`, `minGapMs`, `defaultQuietHoursLocal` (`startHour`, `endHour`), `allowedExtraDomains` (retained for schema compatibility; `:streamify-notifications` allows any structurally valid `https://` host from the Ed25519-signed manifest without a domain whitelist).
- `notifications[]`: `id`, `channel`, `priority`, `bypassQuietHours`, `deliverAtEpochMs`, `jitterWindowMs`, `expiresAtEpochMs`, `content` (localized `title`, `body`, optional `image` with `url`, `sha256`, `maxBytes`), `action` (`"None"` or `"DeepLink"` accepting `simpmusic://...`, `streamify://...`, or structurally validated `https://...` URLs; Android resolves `ACTION_VIEW` across app/browser before pinning an explicit `PendingIntent`, iOS passes `userInfo["url"]` for app-delegate routing, Desktop has no tap routing yet), and `targeting` (reusing `TargetingEvaluator`).

---

## 4. Client Architecture (`:streamify-notifications`)

Implemented as a non-invasive KMP module in `streamify-modules/notifications/`:

1. **`SignedManifestClient` (`commonMain`)**:
   - Multi-origin fetch (Edge CDN primary -> GitHub fallback) with `If-None-Match` (ETag / `304`) and 128 KB response cap.
   - Multi-key `keyId` Ed25519 verification over raw `payloadBase64` bytes **before** JSON decoding (`ignoreUnknownKeys = true`).
   - Anti-rollback (`seq < lastAcceptedSeq`) and expiry (`now > manifestExpiresAtEpochMs`) checks.
2. **`NotificationEvaluator` (`commonMain`, 100% pure functional)**:
   - `evaluate(manifest, state, ctx, nowEpochMs, localHour): EvaluationPlan`
   - Outputs typed intents: `CancelScheduled`, `RetractActive`, `FireNow`, `DeferTo`, and `AuditLog` (`DropReason` per notification).
3. **Platform Delivery**:
   - **Android (`androidMain`)**: `WorkManager` periodic sync gated by `POST_NOTIFICATIONS`, channel-importance-aware budgeting, idempotent `notify(tag = id, id = 0)` + `cancel(tag)` retraction, two-stage scheduled drops, 6h debounced foreground sync for aggressive OEMs, and safe image loading (256 KB WebP, 3s timeout, `BigTextStyle` fallback).
   - **Desktop (`jvmMain`)**: 15-minute wall-clock heartbeat (`Instant.now()` vs `lastSyncEpochMs`) + native OS dispatchers (Windows Toast, macOS `UNUserNotificationCenter`/`osascript`, Linux D-Bus/`notify-send`).
   - **iOS (`iosMain`)**: Real Ed25519 verification, `BGAppRefreshTask` sync, `UNCalendarNotificationTrigger` for scheduled drops, and `removePending`/`Delivered` retraction.
4. **Sovereign Diagnostics (`composeApp`)**:
   - Hidden developer diagnostics screen showing sync origin, HTTP status, `keyId`, `seq`, Android `appStandbyBucket`, channel mute state, `AuditLog` drop reasons, and a "Load Local Draft JSON" dry-run tool.

---

## 5. Phased Rollout

- **Phase 0**: `RFC-007`, `ADR-015`, `/docs/announcement/` contract, and local Ed25519 signing CLI.
- **Phase 1**: GitHub Actions PR verification + Edge CDN deployment pipeline.
- **Phase 2**: `:streamify-notifications` KMP core (`SignedManifestClient`, `NotificationEvaluator`, `commonTest`).
- **Phase 3**: Android `WorkManager` delivery, scheduled drops, retraction, and safe image loading.
- **Phase 4**: Desktop (Windows/macOS/Linux) wall-clock heartbeat & native dispatchers + iOS `BGAppRefreshTask` / `UNUserNotificationCenter`.
- **Phase 5**: Hidden Notification Diagnostics UI & local draft dry-run mode.
