#!/usr/bin/env node

/**
 * CI & local verifier for docs/announcement/notification.json (RFC-007).
 *
 * Enforces:
 *   1. File size <= 128 KB (envelope cap)
 *   2. TUF-Lite Ed25519 signature over raw UTF-8 bytes of payloadBase64
 *   3. Payload schema, pollIntervalHours (4..72), quiet hours, and image size <= 256 KB
 *   4. Optional monotonic sequence check against a previous envelope (--prev <file>)
 *
 * Usage:
 *   node scripts/verify_notification_manifest.js [--file <path>] [--prev <path>]
 */

const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const DEFAULT_FILE = path.resolve(__dirname, '../docs/announcement/notification.json');
const MAX_ENVELOPE_BYTES = 128 * 1024;
const MAX_IMAGE_BYTES = 256 * 1024;
const SPKI_PREFIX = Buffer.from('302a300506032b6570032100', 'hex');

// Hardcoded public keys per keyId (add rotated/backup keys here; never store private keys in CI).
const PINNED_PUBLIC_KEYS = {
  // Override or extend via STREAMIFY_NOTIFICATION_PUBKEYS_JSON='{"notif-2026-primary":"<hex>"}'
};

function parseArgs(argv) {
  const args = { file: DEFAULT_FILE, prev: null };
  for (let i = 2; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--file') args.file = path.resolve(argv[++i]);
    else if (a === '--prev') args.prev = path.resolve(argv[++i]);
    else {
      console.error(`Unknown argument: ${a}`);
      process.exit(1);
    }
  }
  return args;
}

function loadPublicKeyMap() {
  const map = { ...PINNED_PUBLIC_KEYS };
  if (process.env.STREAMIFY_NOTIFICATION_PUBKEYS_JSON) {
    Object.assign(map, JSON.parse(process.env.STREAMIFY_NOTIFICATION_PUBKEYS_JSON));
  }
  if (process.env.STREAMIFY_NOTIFICATION_PUBKEY) {
    map['notif-2026-primary'] = process.env.STREAMIFY_NOTIFICATION_PUBKEY;
  }
  return map;
}

function verifyEnvelope(filePath, pubKeyMap) {
  const stat = fs.statSync(filePath);
  if (stat.size > MAX_ENVELOPE_BYTES) {
    throw new Error(`Envelope exceeds 128 KB cap (${stat.size} bytes)`);
  }

  const envelope = JSON.parse(fs.readFileSync(filePath, 'utf8'));
  if (envelope.schema !== 1) throw new Error(`Unsupported schema: ${envelope.schema}`);
  if (!envelope.keyId || typeof envelope.keyId !== 'string') throw new Error('Missing keyId');
  if (!envelope.sigHex || !/^[0-9a-fA-F]{128}$/.test(envelope.sigHex)) {
    throw new Error('Invalid sigHex (expected 128-char hex Ed25519 signature)');
  }
  if (!envelope.payloadBase64 || typeof envelope.payloadBase64 !== 'string') {
    throw new Error('Missing payloadBase64');
  }

  const pubHex = pubKeyMap[envelope.keyId];
  if (!pubHex || !/^[0-9a-fA-F]{64}$/.test(pubHex)) {
    throw new Error(`No valid public key pinned for keyId=${envelope.keyId}`);
  }

  const pubKey = crypto.createPublicKey({
    key: Buffer.concat([SPKI_PREFIX, Buffer.from(pubHex, 'hex')]),
    format: 'der',
    type: 'spki',
  });

  const ok = crypto.verify(
    null,
    Buffer.from(envelope.payloadBase64, 'utf8'),
    pubKey,
    Buffer.from(envelope.sigHex, 'hex'),
  );
  if (!ok) {
    throw new Error(`Ed25519 signature verification failed for keyId=${envelope.keyId}`);
  }

  const payload = JSON.parse(Buffer.from(envelope.payloadBase64, 'base64url').toString('utf8'));
  validatePayload(payload);
  return { envelope, payload };
}

function assertSafeUrl(rawUrl, label, allowCustomScheme) {
  if (typeof rawUrl !== 'string' || !rawUrl || /[\u0000-\u0020]/.test(rawUrl)) {
    throw new Error(`${label} must be a non-empty URL without whitespace`);
  }
  if (allowCustomScheme && rawUrl.startsWith('streamify://')) {
    if (rawUrl.length <= 'streamify://'.length) {
      throw new Error(`${label} streamify:// URL must have a target`);
    }
    return;
  }
  if (!rawUrl.startsWith('https://')) {
    throw new Error(`${label} must start with https://${allowCustomScheme ? ' or streamify://' : ''}`);
  }
  const authority = rawUrl.slice('https://'.length).split(/[/?#]/)[0];
  if (!authority || authority.includes('@') || authority.includes('\\')) {
    throw new Error(`${label} contains invalid authority or userinfo`);
  }
  let parsed;
  try {
    parsed = new URL(rawUrl);
  } catch {
    throw new Error(`${label} is not a valid URL`);
  }
  if (parsed.username || parsed.password) {
    throw new Error(`${label} must not contain userinfo`);
  }
}

function validatePayload(p) {
  if (!Number.isInteger(p.seq) || p.seq < 1) throw new Error('seq must be a positive integer');
  if (typeof p.issuedAtEpochMs !== 'number') throw new Error('issuedAtEpochMs must be a number');
  if (p.issuedAtEpochMs > Date.now() + 60_000) {
    throw new Error('issuedAtEpochMs must not be in the future');
  }
  if (typeof p.manifestExpiresAtEpochMs !== 'number' || p.manifestExpiresAtEpochMs <= p.issuedAtEpochMs) {
    throw new Error('manifestExpiresAtEpochMs must be > issuedAtEpochMs');
  }
  if (typeof p.notificationsEnabled !== 'boolean') throw new Error('notificationsEnabled must be boolean');
  if (p.pollIntervalHours !== undefined) {
    if (!Number.isInteger(p.pollIntervalHours) || p.pollIntervalHours < 4 || p.pollIntervalHours > 72) {
      throw new Error('pollIntervalHours must be an integer in 4..72');
    }
  }
  if (p.governance) {
    const g = p.governance;
    if (g.maxNotificationsPerDay !== undefined && (!Number.isInteger(g.maxNotificationsPerDay) || g.maxNotificationsPerDay < 0)) {
      throw new Error('governance.maxNotificationsPerDay must be >= 0');
    }
    if (g.defaultQuietHoursLocal) {
      const { startHour, endHour } = g.defaultQuietHoursLocal;
      if (!Number.isInteger(startHour) || startHour < 0 || startHour > 23 || !Number.isInteger(endHour) || endHour < 0 || endHour > 23) {
        throw new Error('governance.defaultQuietHoursLocal hours must be in 0..23');
      }
    }
  }
  if (!Array.isArray(p.notifications)) throw new Error('notifications must be an array');

  const seenIds = new Set();
  for (const n of p.notifications) {
    if (!n.id || typeof n.id !== 'string') throw new Error('notification.id must be a non-empty string');
    if (seenIds.has(n.id)) throw new Error(`Duplicate notification id: ${n.id}`);
    seenIds.add(n.id);
    if (!n.channel || typeof n.channel !== 'string') throw new Error(`notification ${n.id} missing channel`);
    if (typeof n.deliverAtEpochMs === 'number' && typeof n.expiresAtEpochMs === 'number' && n.expiresAtEpochMs <= n.deliverAtEpochMs) {
      throw new Error(`notification ${n.id}: expiresAtEpochMs must be > deliverAtEpochMs`);
    }
    if (n.content && typeof n.content === 'object') {
      for (const [locale, loc] of Object.entries(n.content)) {
        if (loc.image) {
          if (loc.image.maxBytes !== undefined && loc.image.maxBytes > MAX_IMAGE_BYTES) {
            throw new Error(`notification ${n.id} (${locale}): image.maxBytes exceeds 256 KB`);
          }
          if (typeof loc.image.url === 'string') {
            assertSafeUrl(loc.image.url, `${n.id} (${locale}) image.url`, false);
          }
        }
      }
    }
    if (n.action && n.action.type === 'DeepLink') {
      assertSafeUrl(n.action.url, `${n.id} action.url`, true);
    }
  }
}

function main() {
  const args = parseArgs(process.argv);
  if (!fs.existsSync(args.file)) {
    console.error(`Manifest not found: ${args.file}`);
    process.exit(1);
  }
  const pubKeyMap = loadPublicKeyMap();
  const current = verifyEnvelope(args.file, pubKeyMap);

  if (args.prev && fs.existsSync(args.prev)) {
    const prevRaw = JSON.parse(fs.readFileSync(args.prev, 'utf8'));
    const prevPayload = JSON.parse(Buffer.from(prevRaw.payloadBase64, 'base64url').toString('utf8'));
    if (current.payload.seq <= prevPayload.seq) {
      throw new Error(`Rollback rejected: current seq=${current.payload.seq} must be > previous seq=${prevPayload.seq}`);
    }
  }

  console.log(`OK: verified ${args.file} (keyId=${current.envelope.keyId}, seq=${current.payload.seq}, notifications=${current.payload.notifications.length})`);
}

main();
