#!/usr/bin/env node

/**
 * TUF-Lite Ed25519 signing & verification CLI for docs/announcement/notification.json (RFC-007).
 *
 * Signs the raw UTF-8 bytes of `payloadBase64` (never in-band JSON fields) so clients
 * verify before parsing and remain forward-compatible across schema additions.
 *
 * Usage:
 *   node scripts/sign_notification.js --keygen
 *   STREAMIFY_NOTIFICATION_KEY=<hex> node scripts/sign_notification.js --sign <payload.json> [--out <out.json>] [--key-id <id>]
 *   STREAMIFY_NOTIFICATION_PUBKEY=<hex> node scripts/sign_notification.js --verify [notification.json]
 */

const crypto = require('crypto');
const fs = require('fs');
const path = require('path');

const DEFAULT_OUT = path.resolve(__dirname, '../docs/announcement/notification.json');
const PKCS8_PREFIX = Buffer.from('302e020100300506032b657004220420', 'hex');
const SPKI_PREFIX = Buffer.from('302a300506032b6570032100', 'hex');

function parseArgs(argv) {
  const args = { mode: null, input: null, out: DEFAULT_OUT, keyId: 'notif-2026-primary' };
  for (let i = 2; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--keygen') args.mode = 'keygen';
    else if (a === '--sign') { args.mode = 'sign'; args.input = argv[++i]; }
    else if (a === '--verify') { args.mode = 'verify'; args.input = argv[i + 1] && !argv[i + 1].startsWith('--') ? argv[++i] : DEFAULT_OUT; }
    else if (a === '--out') args.out = path.resolve(argv[++i]);
    else if (a === '--key-id') args.keyId = argv[++i];
    else {
      console.error(`Unknown argument: ${a}`);
      process.exit(1);
    }
  }
  return args;
}

function keygen() {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('ed25519');
  const privDer = privateKey.export({ type: 'pkcs8', format: 'der' });
  const pubDer = publicKey.export({ type: 'spki', format: 'der' });
  const privHex = privDer.subarray(privDer.length - 32).toString('hex');
  const pubHex = pubDer.subarray(pubDer.length - 32).toString('hex');
  console.log('Generated Ed25519 keypair (keep private key local, never in GitHub Secrets):');
  console.log(`STREAMIFY_NOTIFICATION_KEY=${privHex}`);
  console.log(`STREAMIFY_NOTIFICATION_PUBKEY=${pubHex}`);
}

function sign(payloadPath, outPath, keyId) {
  const rawPrivHex = process.env.STREAMIFY_NOTIFICATION_KEY;
  if (!rawPrivHex || !/^[0-9a-fA-F]{64}$/.test(rawPrivHex)) {
    console.error('STREAMIFY_NOTIFICATION_KEY (64-char hex Ed25519 seed) is required.');
    process.exit(1);
  }
  if (!payloadPath || !fs.existsSync(payloadPath)) {
    console.error(`Payload file not found: ${payloadPath}`);
    process.exit(1);
  }

  const rawPayload = fs.readFileSync(payloadPath, 'utf8');
  const parsed = JSON.parse(rawPayload);
  validatePayload(parsed);

  const privBytes = Buffer.from(rawPrivHex, 'hex');
  const privateKey = crypto.createPrivateKey({
    key: Buffer.concat([PKCS8_PREFIX, privBytes]),
    format: 'der',
    type: 'pkcs8',
  });
  const publicKey = crypto.createPublicKey(privateKey);
  const pubDer = publicKey.export({ type: 'spki', format: 'der' });
  const pubHex = pubDer.subarray(pubDer.length - 32).toString('hex');

  const payloadBase64 = Buffer.from(rawPayload, 'utf8').toString('base64url');
  const sigHex = crypto.sign(null, Buffer.from(payloadBase64, 'utf8'), privateKey).toString('hex');

  const envelope = {
    schema: 1,
    keyId,
    sigHex,
    payloadBase64,
  };

  fs.mkdirSync(path.dirname(outPath), { recursive: true });
  fs.writeFileSync(outPath, JSON.stringify(envelope, null, 2) + '\n', 'utf8');
  console.log(`Signed ${outPath} (keyId=${keyId}, seq=${parsed.seq}, pubKey=${pubHex})`);
}

function verify(envelopePath) {
  const rawPubHex = process.env.STREAMIFY_NOTIFICATION_PUBKEY;
  if (!rawPubHex || !/^[0-9a-fA-F]{64}$/.test(rawPubHex)) {
    console.error('STREAMIFY_NOTIFICATION_PUBKEY (64-char hex Ed25519 public key) is required.');
    process.exit(1);
  }
  if (!fs.existsSync(envelopePath)) {
    console.error(`Envelope file not found: ${envelopePath}`);
    process.exit(1);
  }

  const envelope = JSON.parse(fs.readFileSync(envelopePath, 'utf8'));
  if (envelope.schema !== 1 || !envelope.keyId || !envelope.sigHex || !envelope.payloadBase64) {
    console.error('Invalid TUF-Lite envelope fields.');
    process.exit(1);
  }

  const pubKey = crypto.createPublicKey({
    key: Buffer.concat([SPKI_PREFIX, Buffer.from(rawPubHex, 'hex')]),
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
    console.error('Ed25519 signature verification FAILED.');
    process.exit(1);
  }

  const decoded = JSON.parse(Buffer.from(envelope.payloadBase64, 'base64url').toString('utf8'));
  validatePayload(decoded);
  console.log(`Verified ${envelopePath} (keyId=${envelope.keyId}, seq=${decoded.seq}, notifications=${decoded.notifications.length})`);
}

function validatePayload(p) {
  if (!Number.isInteger(p.seq) || p.seq < 1) throw new Error('seq must be a positive integer');
  if (typeof p.issuedAtEpochMs !== 'number') throw new Error('issuedAtEpochMs is required');
  if (typeof p.manifestExpiresAtEpochMs !== 'number' || p.manifestExpiresAtEpochMs <= p.issuedAtEpochMs) {
    throw new Error('manifestExpiresAtEpochMs must be > issuedAtEpochMs');
  }
  if (typeof p.notificationsEnabled !== 'boolean') throw new Error('notificationsEnabled must be boolean');
  if (!Array.isArray(p.notifications)) throw new Error('notifications must be an array');
}

const args = parseArgs(process.argv);
if (args.mode === 'keygen') keygen();
else if (args.mode === 'sign') sign(args.input, args.out, args.keyId);
else if (args.mode === 'verify') verify(args.input);
else {
  console.error('Specify --keygen, --sign <payload.json>, or --verify [notification.json]');
  process.exit(1);
}
