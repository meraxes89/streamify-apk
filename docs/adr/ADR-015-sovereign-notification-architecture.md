# ADR-015: Sovereign Zero-Firebase Notification Architecture
* Status: Proposed
* Date: 2026-11-30
* Verified against: 358012400edeb418f4cdcda0da281139abc10650

## Context

Streamify's announcement engine (`AnnouncementEngine`, `docs/announcements/manifest.json`) only evaluates and displays messages when the UI launches (`HomeScreen`). Users who do not open the app miss release updates, security notices, and scheduled drops.

Constraints and forces at decision time:
1. **No Firebase / GMS**: Streamify's sovereign model excludes Firebase Cloud Messaging (FCM) and proprietary push SDKs.
2. **Blast-radius isolation**: OS tray notifications must be decoupled from in-app launch modals so a kill-switch or schema change in one does not affect the other.
3. **Cryptographic & operational hardening**:
   - In-band JSON signatures break forward compatibility when fields are added or reordered.
   - Missing monotonic sequence numbers and expiry bounds allow rollback/freeze attacks.
   - Single-key pinning without `keyId` prevents key rotation.
   - Serving runtime clients directly from `raw.githubusercontent.com` hits IP-based `429` rate limits behind mobile CGNAT.
   - Aggressive polling (2–4h) and missing quiet-hours logic cause Android Standby Bucket demotion and 3 AM wakeups.

Alternatives considered and rejected:
- **FCM data-only push**: Rejected due to external Firebase/GMS dependency.
- **Reusing `docs/announcements/manifest.json` with in-band `signatureHex`**: Rejected due to blast-radius coupling and JSON canonicalization fragility.
- **Polling `raw.githubusercontent.com` directly every 2–4h**: Rejected due to CGNAT throttling and Android battery/Standby Bucket penalties.

## Decision

Adopt the architecture specified in [RFC-007](../rfc/RFC-007-sovereign-notifications.md):

1. **Separate Control Plane**: Store OS notification payloads in `/docs/announcement/notification.json`, independent of `/docs/announcements/manifest.json`.
2. **TUF-Lite Envelope**: Sign exact `payloadBase64` UTF-8 bytes with Ed25519 inside `{ schema, keyId, sigHex, payloadBase64 }`. Clients verify against a hardcoded multi-key `keyId` map **before** JSON decoding (`ignoreUnknownKeys = true`), enforcing monotonic `seq` (`lastAcceptedSeq`) and `manifestExpiresAtEpochMs`. Private keys remain local; GitHub Actions holds only public keys.
3. **GitOps Source, Edge CDN Primary**: GitHub is the source of truth; GitHub Actions verifies signatures/monotonicity and publishes static artifacts to Cloudflare Pages/R2 (primary) with GitHub Raw/Pages as fallback. Polling cadence is driven by `pollIntervalHours` (clamped `4..72`, defaulting to 12–24h).
4. **Non-Invasive KMP Module (`:streamify-notifications`)**: Place shared `SignedManifestClient` and pure-functional `NotificationEvaluator` in `streamify-modules/notifications/`, following [ADR-004](ADR-004-ioc-streamify-modules.md).
5. **Platform Delivery**:
   - **Android**: `WorkManager` gated by `POST_NOTIFICATIONS`, channel-importance-aware budgeting, idempotent `notify(tag, 0)` + `cancel(tag)` retraction, two-stage scheduled drops, 6h debounced foreground sync, quiet hours + `fnv1a` jitter, and allowlisted/capped image fetching.
   - **Desktop (`jvmMain`)**: 15-minute wall-clock heartbeat (`Instant.now()`) + native OS notification dispatchers.
   - **iOS (`iosMain`)**: Real Ed25519 verification, `BGAppRefreshTask` sync, and `UNCalendarNotificationTrigger` scheduled drops with `removePending`/`Delivered` retraction.
   - **Observability**: Hidden developer diagnostics screen with `AuditLog` drop reasons and local draft JSON dry-run.

## Consequences

- **Positive**: Zero external push/analytics dependencies; forward-compatible signing with key rotation and anti-rollback; resilient against CGNAT throttling, Doze/Standby demotion, and 3 AM wakeups; clean separation between modals and OS notifications.
- **Negative**: Without FCM/APNs, delivery is bounded by OS background windows (`WorkManager` on Android; `BGAppRefreshTask`/foreground on iOS; tray/heartbeat on Desktop) rather than sub-second push, and requires maintaining a Cloudflare Pages/R2 static deployment target.
- **Follow-up**: Implement Phases 1–5 per [RFC-007](../rfc/RFC-007-sovereign-notifications.md).

## Compliance

- `scripts/verify_docs.py` verifies the `doc-verified-against` pin on this ADR.
- GitHub Actions PR checks verify `sigHex` and monotonic `seq` on `/docs/announcement/notification.json` before merge.
- `:streamify-notifications` `commonTest` suite enforces pure evaluator invariants (anti-rollback, key rotation, revocation, quiet hours, jitter, and daily caps).
