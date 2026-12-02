#!/usr/bin/env node

/**
 * Emit `manifest.sig` for a web-wasm bundle zip.
 *
 * The signed payload is EXACTLY the lowercase hex SHA-256 of the zip file,
 * matching `verify_manifest_signature(actual_zip_hash.as_bytes(), …)` in
 * server-rs/src/platform/update_bundle.rs (the signed value must equal the
 * archive's SHA-256 hex string used in SHA256SUMS).
 *
 * The signature is base64. The Ed25519 private key is a 32-byte seed in hex
 * in env (default name STREAMIFY_BUNDLE_SIGNING_KEY), the same key layout
 * used by scripts/sign_version_json.js. `server-rs/pubkey.pem` must contain
 * the matching Ed25519 public key.
 *
 * NOTE: this script is not exercised in CI by default; it is guarded by the
 * presence of the secret. Verify locally before enabling.
 */
const crypto = require('crypto');
const fs = require('fs');

function arg(name, fallback) {
  const i = process.argv.indexOf(`--${name}`);
  return i !== -1 && process.argv[i + 1] ? process.argv[i + 1] : fallback;
}

const zipPath = arg('zip');
const outPath = arg('out', 'release/manifest.sig');
const keyEnv = arg('key-env', 'STREAMIFY_BUNDLE_SIGNING_KEY');

if (!zipPath) {
  console.error('--zip <path-to-web-wasm.zip> is required');
  process.exit(1);
}

const rawPrivHex = process.env[keyEnv];
if (!rawPrivHex) {
  console.error(`${keyEnv} environment variable is required`);
  process.exit(1);
}

const privBytes = Buffer.from(rawPrivHex, 'hex');
if (privBytes.length !== 32) {
  console.error('private key seed must be 32 bytes (64 hex chars)');
  process.exit(1);
}

const pkcs8Prefix = Buffer.from('302e020100300506032b657004220420', 'hex');
const privateKey = crypto.createPrivateKey({
  key: Buffer.concat([pkcs8Prefix, privBytes]),
  format: 'der',
  type: 'pkcs8',
});

const zipBytes = fs.readFileSync(zipPath);
const payload = crypto.createHash('sha256').update(zipBytes).digest('hex');

const signature = crypto.sign(null, Buffer.from(payload, 'utf8'), privateKey);
const signatureB64 = signature.toString('base64');

const publicKey = crypto.createPublicKey(privateKey);
if (!crypto.verify(null, Buffer.from(payload, 'utf8'), publicKey, signature)) {
  console.error('Self-verification failed');
  process.exit(1);
}

fs.writeFileSync(outPath, signatureB64 + '\n', 'utf8');
console.log('Signed payload (sha256 hex):', payload);
console.log('Wrote', outPath);
