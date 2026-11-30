# Streamify Sovereign OS Notification Contract

This directory houses `/docs/announcement/notification.json` (source of truth for OS tray notifications), governed by [RFC-007](../rfc/RFC-007-sovereign-notifications.md) and [ADR-015](../adr/ADR-015-sovereign-notification-architecture.md).

> [!IMPORTANT]
> This file is strictly isolated from `docs/announcements/manifest.json` (in-app launch modals & inbox).

---

## 1. TUF-Lite Envelope (`notification.json`)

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

## 2. Decoded Payload Schema

```json
{
  "seq": 1,
  "issuedAtEpochMs": 1764500000000,
  "manifestExpiresAtEpochMs": 1765709600000,
  "notificationsEnabled": true,
  "pollIntervalHours": 12,
  "revokedIds": [],
  "governance": {
    "maxNotificationsPerDay": 1,
    "minGapMs": 21600000,
    "defaultQuietHoursLocal": { "startHour": 22, "endHour": 8 },
    "allowedExtraDomains": []
  },
  "notifications": []
}
```

### Key Invariants
- **Anti-rollback**: `seq` must strictly increase on every publish; clients reject `seq < lastAcceptedSeq`.
- **Anti-freeze**: Clients reject manifests where `now > manifestExpiresAtEpochMs`.
- **Adaptive polling**: `pollIntervalHours` is clamped client-side to `4..72` (default `12–24` normally; `4` pre-launch).
- **Quiet hours & jitter**: Non-bypassing notifications defer to `defaultQuietHoursLocal.endHour` plus deterministic per-device jitter (`fnv1a(installId + id) % jitterWindowMs`).

---

## 3. Local Signing Workflow

Private keys **never** live in GitHub Secrets. Sign locally before committing:

```bash
# 1. Generate a keypair locally (one-time)
node scripts/sign_notification.js --keygen

# 2. Sign a draft payload into docs/announcement/notification.json
export STREAMIFY_NOTIFICATION_KEY="<64-char-hex-private-key>"
node scripts/sign_notification.js --sign path/to/payload.json --key-id notif-2026-primary

# 3. Verify envelope locally (uses public key only)
export STREAMIFY_NOTIFICATION_PUBKEY="<64-char-hex-public-key>"
node scripts/sign_notification.js --verify docs/announcement/notification.json
```
