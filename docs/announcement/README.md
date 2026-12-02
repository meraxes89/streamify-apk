# Streamify Sovereign OS Notification Contract

This directory houses `/docs/announcement/notification.json` (source of truth for OS system-tray / scheduled notifications), governed by [RFC-007](../rfc/RFC-007-sovereign-notifications.md) and [ADR-015](../adr/ADR-015-sovereign-notification-architecture.md).

> [!IMPORTANT]
> This file is strictly isolated from [`docs/announcements/manifest.json`](../announcements/manifest.json) (in-app launch modals & What's New inbox). Both share the same pinned release public key (`PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX` in `RemoteSecurity.kt`) by default, but have independent endpoints, schemas, and polling cadences.

---

## 1. Endpoints & Distribution

Clients poll in order (`SignedManifestClient`, 15s timeout, 128 KB max envelope, HTTP `ETag` / `304 Not Modified`):

1. `https://notifications.streamify.app/v1/notification.json` (Edge CDN)
2. `https://raw.githubusercontent.com/meraxes89/streamify-apk/main/docs/announcement/notification.json` (GitHub Raw fallback)

- **Key pinning**: `NotificationRuntimeConfig.DEFAULT_KEY_RING` maps `"notif-2026-primary"` to `PinnedManifestSignatureVerifier.PINNED_STREAMIFY_RELEASE_PUBKEY_HEX` (`6e7e1c77f43e3694677340a27c3872d42932f5cdfd9e4520c00e9bbe72dc93cf`).
- **CI verification**: [`.github/workflows/notifications-gitops.yml`](../../.github/workflows/notifications-gitops.yml) verifies `sigHex` and monotonic `seq` against `vars.STREAMIFY_NOTIFICATION_PUBKEY` (or `vars.STREAMIFY_NOTIFICATION_PUBKEYS_JSON`) on every PR/push touching `docs/announcement/notification.json`.

---

## 2. TUF-Lite Envelope (`notification.json`)

```json
{
  "schema": 1,
  "keyId": "notif-2026-primary",
  "sigHex": "<128-char Ed25519 signature over raw UTF-8 bytes of payloadBase64>",
  "payloadBase64": "<base64url of exact notification payload JSON>"
}
```

Clients verify `sigHex` against the public key for `keyId` **before** parsing `payloadBase64` (`ignoreUnknownKeys = true`).

---

## 3. Decoded Payload Schema

### Root Fields (`NotificationPayload`)

| Field | Type | Default | Description |
|---|---|---|---|
| `seq` | `Long` | *(required)* | Strictly increasing sequence number. Clients reject `seq < lastAcceptedSeq` (anti-rollback). |
| `issuedAtEpochMs` | `Long` | *(required)* | UTC epoch ms when the payload was generated. |
| `manifestExpiresAtEpochMs` | `Long` | *(required)* | UTC epoch ms after which clients reject the manifest (anti-freeze). |
| `notificationsEnabled` | `Boolean` | `true` | Global kill-switch. `false` cancels all scheduled work and retracts active tray notifications. |
| `pollIntervalHours` | `Int` | `12` | Desired poll interval in hours (clamped client-side to `4..72`). |
| `revokedIds` | `Array<String>` | `[]` | Notification IDs to cancel from schedules and retract from the OS tray immediately. |
| `governance` | `Object` | *(defaults)* | Global pacing, quiet hours, and extra allowlisted domains. |
| `notifications` | `Array<NotificationItem>` | `[]` | List of OS notification items to evaluate. |

### Governance Object (`NotificationGovernance`)

| Field | Type | Default | Description |
|---|---|---|---|
| `maxNotificationsPerDay` | `Int` | `1` | Maximum notifications delivered per device per day. |
| `minGapMs` | `Long` | `21600000` (6h) | Minimum cooldown between deliveries. |
| `defaultQuietHoursLocal` | `QuietHours` | `{"startHour":22,"endHour":8}` | Local-time quiet window (`0..23`). Deferred items fire at `endHour` + jitter. |
| `allowedExtraDomains` | `Array<String>` | `[]` | Deprecated/no-op for `:streamify-notifications` (kept for JSON backwards compatibility; any structurally valid `https://` URL in the Ed25519-signed manifest is allowed without a domain whitelist). |

### Notification Item (`NotificationItem`)

| Field | Type | Default | Description |
|---|---|---|---|
| `id` | `String` | *(required)* | Unique notification ID (e.g. `"release_v1_1_0"`). Used for deduplication and `revokedIds`. |
| `channel` | `String` | *(required)* | Logical channel name (e.g. `"releases"`, `"general"`). Users can mute channels in OS/app settings. |
| `priority` | `Int` | `100` | Relative priority when multiple items are eligible. |
| `bypassQuietHours` | `Boolean` | `false` | Set `true` only for urgent security/outage alerts. |
| `deliverAtEpochMs` | `Long` | `0` | Earliest UTC epoch ms to deliver (`0` = immediate). |
| `jitterWindowMs` | `Long` | `0` | Deterministic per-device spread (`fnv1a(installId + id) % jitterWindowMs`) to avoid thundering herds. |
| `expiresAtEpochMs` | `Long` | `Long.MAX_VALUE` | UTC epoch ms after which the notification is dropped (`EXPIRED`). |
| `content` | `Map<String, LocalizedContent>` | `{}` | Locale map (`"en"`, `"es"`, etc.) with `title`, `body`, and optional `image` (`url`, optional `sha256`, `maxBytes = 262144`). |
| `action` | `NotificationAction` | `{"type":"None"}` | `"None"` (opens app) or `"DeepLink"` with `simpmusic://...` (in-app screen), `streamify://...` (legacy/special routes), or any structurally valid `https://...` URL (Android resolves app match first, then browser; no `http://`, userinfo, backslash, whitespace, IPv6, or invalid ports). |
| `targeting` | `NotificationTargeting` | *(all)* | `platforms`, `minVersion`, `maxVersion`, `locales`, `channels` (`"stable"`, etc.), and `rolloutPercent` (`0..100`). |

### Complete Example Draft Payload (`payload.json`)

```json
{
  "seq": 1,
  "issuedAtEpochMs": 1764500000000,
  "manifestExpiresAtEpochMs": 1767092000000,
  "notificationsEnabled": true,
  "pollIntervalHours": 12,
  "revokedIds": [],
  "governance": {
    "maxNotificationsPerDay": 1,
    "minGapMs": 21600000,
    "defaultQuietHoursLocal": { "startHour": 22, "endHour": 8 },
    "allowedExtraDomains": []
  },
  "notifications": [
    {
      "id": "streamify_v1_1_0_available",
      "channel": "releases",
      "priority": 100,
      "bypassQuietHours": false,
      "deliverAtEpochMs": 0,
      "jitterWindowMs": 3600000,
      "expiresAtEpochMs": 1767092000000,
      "content": {
        "en": {
          "title": "Streamify v1.1.0 is out",
          "body": "Includes HomeBrain personalization and Sync v5 reliability upgrades."
        }
      },
      "action": {
        "type": "DeepLink",
        "url": "https://github.com/meraxes89/streamify-apk/releases"
      },
      "targeting": {
        "platforms": ["android", "desktop"],
        "minVersion": "1.0.0",
        "maxVersion": "1.0.99",
        "locales": [],
        "channels": ["stable"],
        "rolloutPercent": 100
      }
    }
  ]
}
```

---

## 4. Repo Owner Operating Procedures

> [!CAUTION]
> Private keys **never** live in GitHub Secrets or the repository. Sign locally on your machine before committing.

### One-Time Setup (Repo Owner)
1. Ensure GitHub repository variable `STREAMIFY_NOTIFICATION_PUBKEY` matches your Ed25519 public key hex (`6e7e1c77f43e3694677340a27c3872d42932f5cdfd9e4520c00e9bbe72dc93cf` by default, matching `RemoteSecurity.kt`).
2. Keep your corresponding 64-char hex Ed25519 private key in a local secret manager (never commit it).

### Scenario A: Push a New OS Notification
1. Create or update a draft `payload.json` (incrementing `seq` strictly above the previous published `seq`, and setting `issuedAtEpochMs` / `manifestExpiresAtEpochMs`).
2. Sign it into `docs/announcement/notification.json`:
   ```bash
   STREAMIFY_NOTIFICATION_KEY="<64-char-hex-private-key>" \
     node scripts/sign_notification.js --sign path/to/payload.json --key-id notif-2026-primary
   ```
3. Verify the signed envelope locally (checks signature + monotonic `seq` if a previous file exists):
   ```bash
   STREAMIFY_NOTIFICATION_PUBKEY="6e7e1c77f43e3694677340a27c3872d42932f5cdfd9e4520c00e9bbe72dc93cf" \
     node scripts/verify_notification_manifest.js --file docs/announcement/notification.json
   ```
4. Commit `docs/announcement/notification.json` (never commit your draft private key) and merge to `main`.

### Scenario B: Retract a Bad Notification or Disable All Notifications
1. **Retract one item:** Add its `id` to `"revokedIds"` in `payload.json` and increment `seq`.
2. **Global kill-switch:** Set `"notificationsEnabled": false` in `payload.json` and increment `seq`.
3. Re-sign with `scripts/sign_notification.js`, verify, and push to `main`. Connected clients will cancel pending schedules and retract active tray items on their next poll.
