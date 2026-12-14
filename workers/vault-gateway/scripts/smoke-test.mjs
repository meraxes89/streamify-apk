#!/usr/bin/env node
/**
 * Live Phase 1 end-to-end smoke test for Streamify Vault V3.
 * Creates an ephemeral Supabase Auth user, tests Postgres invariants,
 * streams a chunk & packfile through live CF Worker -> private GitHub Release,
 * signs CDN URLs, verifies Range bytes from objects.githubusercontent.com,
 * tests trash/orphan-restore/empty-trash, and cleans up all ephemeral records.
 */
import assert from "node:assert/strict";
import crypto from "node:crypto";
import fs from "node:fs";
import path from "node:path";

const REPO_ROOT = path.resolve(import.meta.dirname, "../../..");
const WORKER_URL = process.env.VAULT_GATEWAY_URL || "https://streamify-vault-gateway.zephyr4289.workers.dev";
const SUPABASE_URL = "https://dbgtvzgwixerhnwvhtil.supabase.co";

function loadDotEnvLocal() {
  const envPath = path.join(REPO_ROOT, ".env.local");
  if (!fs.existsSync(envPath)) return {};
  return Object.fromEntries(
    fs
      .readFileSync(envPath, "utf8")
      .split("\n")
      .filter((l) => l && !l.startsWith("#") && l.includes("="))
      .map((l) => {
        const idx = l.indexOf("=");
        return [l.slice(0, idx).trim(), l.slice(idx + 1).trim()];
      }),
  );
}

async function sbRest(serviceKey, relPath, opts = {}) {
  const res = await fetch(`${SUPABASE_URL}${relPath}`, {
    method: opts.method || "GET",
    headers: {
      apikey: serviceKey,
      Authorization: `Bearer ${opts.userJwt || serviceKey}`,
      "Content-Type": "application/json",
      ...(opts.headers || {}),
    },
    body: opts.body ? JSON.stringify(opts.body) : undefined,
  });
  const text = await res.text();
  return { status: res.status, data: text ? JSON.parse(text) : null };
}

async function main() {
  const env = loadDotEnvLocal();
  const serviceKey = process.env.SUPABASE_SERVICE_ROLE_KEY || env.SUPABASE_SERVICE_ROLE_KEY;
  const sbPat = process.env.SUPABASE_PAT || env.SUPABASE_PAT;
  const projectRef = process.env.SUPABASE_PROJECT_REF || env.SUPABASE_PROJECT_REF;
  const ghPat = process.env.GH_VAULT_PAT || env.GH_VAULT_PAT;
  assert(serviceKey && sbPat && projectRef && ghPat, "Missing credentials in .env.local");

  const email = `vault-smoke-${Date.now()}@example.com`;
  const password = `SmokeTest!${crypto.randomBytes(12).toString("hex")}`;
  let userId = null;
  const createdAssets = []; // { shardKey, assetId }

  try {
    // 1. Create ephemeral Supabase user & obtain real ES256 JWT
    const createUserRes = await sbRest(serviceKey, "/auth/v1/admin/users", {
      method: "POST",
      body: { email, password, email_confirm: true },
    });
    assert.equal(createUserRes.status, 200, `Create user failed: ${JSON.stringify(createUserRes)}`);
    userId = createUserRes.data.id;

    const loginRes = await sbRest(serviceKey, "/auth/v1/token?grant_type=password", {
      method: "POST",
      body: { email, password },
    });
    assert.equal(loginRes.status, 200, "User password login failed");
    const jwt = loginRes.data.access_token;
    assert(jwt, "Missing access_token");
    console.log("1. Ephemeral Supabase user JWT acquired");

    // 2. Test root NULLS NOT DISTINCT folder & file invariants + reserve_vault_upload
    const f1 = await sbRest(serviceKey, "/rest/v1/rpc/create_vault_folder", {
      method: "POST",
      userJwt: jwt,
      body: { p_parent_id: null, p_name: "Movies" },
    });
    assert.equal(f1.status, 200);
    const f1Dup = await sbRest(serviceKey, "/rest/v1/rpc/create_vault_folder", {
      method: "POST",
      userJwt: jwt,
      body: { p_parent_id: null, p_name: "Movies" },
    });
    assert.equal(f1Dup.status, 409, "Root NULLS NOT DISTINCT must reject duplicate folder name");

    const samplePayload = Buffer.from("STREAMIFY_VAULT_V3_SMOKE_CHUNK_0_PAYLOAD_" + "A".repeat(128));
    const reserveRes = await sbRest(serviceKey, "/rest/v1/rpc/reserve_vault_upload", {
      method: "POST",
      userJwt: jwt,
      body: {
        p_folder_id: f1.data.folder_id,
        p_name: "Dune.mkv",
        p_size_bytes: samplePayload.length,
        p_mime_type: "video/x-matroska",
        p_media_category: "VIDEO",
        p_chunk_size: 67108864,
        p_chunk_count: 1,
        p_frame_size: 1048576,
        p_wrapped_dek: "wrapped_dek_test",
        p_blake3_hex: "deadbeef",
      },
    });
    assert.equal(reserveRes.status, 200, `reserve_vault_upload failed: ${JSON.stringify(reserveRes)}`);
    const reserved = reserveRes.data[0];
    console.log("2. Postgres folder uniqueness & upload reservation verified");

    // 3. Live CF Worker PUT /v2/ingest/chunk -> GitHub Private Release
    const ingestRes = await fetch(
      `${WORKER_URL}/v2/ingest/chunk?file_id=${reserved.file_id}&version=1&chunk_index=0&plain_size=${samplePayload.length}&blake3_hex=deadbeef`,
      {
        method: "PUT",
        headers: {
          Authorization: `Bearer ${jwt}`,
          "Content-Length": String(samplePayload.length),
        },
        body: samplePayload,
      },
    );
    const ingestJson = await ingestRes.json();
    assert.equal(ingestRes.status, 201, `CF Worker ingest failed: ${JSON.stringify(ingestJson)}`);
    createdAssets.push({ assetId: ingestJson.remote_asset_id, releasePk: ingestJson.release_pk });

    const commitRes = await sbRest(serviceKey, "/rest/v1/rpc/commit_vault_file", {
      method: "POST",
      userJwt: jwt,
      body: { p_file_id: reserved.file_id },
    });
    assert.equal(commitRes.status, 200, `commit_vault_file failed: ${JSON.stringify(commitRes)}`);
    console.log("3. Live chunk upload & atomic file commit verified");

    // 4. Live CF Worker PUT /v2/ingest/pack (1 small file + 1 thumb for Dune.mkv)
    const smallFileBytes = Buffer.from("SMALL_PACKED_SONG_BYTES_123456");
    const thumbBytes = Buffer.from("WEBP_THUMB_20KB_MOCK");
    const packBody = Buffer.concat([smallFileBytes, thumbBytes]);
    const manifest = [
      {
        kind: "FILE",
        folder_id: f1.data.folder_id,
        name: "track.flac",
        size_bytes: smallFileBytes.length,
        mime_type: "audio/flac",
        media_category: "AUDIO",
        wrapped_dek_b64: "dek_flac",
        blake3_hex: "b3_flac",
        pack_offset: 0,
        stored_size: smallFileBytes.length,
      },
      {
        kind: "THUMB",
        file_id: reserved.file_id,
        pack_offset: smallFileBytes.length,
        stored_size: thumbBytes.length,
      },
    ];
    const packRes = await fetch(`${WORKER_URL}/v2/ingest/pack`, {
      method: "PUT",
      headers: {
        Authorization: `Bearer ${jwt}`,
        "Content-Length": String(packBody.length),
        "X-Pack-Manifest": Buffer.from(JSON.stringify(manifest)).toString("base64"),
      },
      body: packBody,
    });
    const packJson = await packRes.json();
    assert.equal(packRes.status, 201, `Pack ingest failed: ${JSON.stringify(packJson)}`);
    createdAssets.push({ assetId: packJson.remote_asset_id, releasePk: packJson.release_pk });
    console.log("4. Live Packfile Arena ingest & commit verified");

    // 5. Live POST /v2/sign & Direct CDN Range download
    const signRes = await fetch(`${WORKER_URL}/v2/sign`, {
      method: "POST",
      headers: { Authorization: `Bearer ${jwt}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        file_id: reserved.file_id,
        chunk_indices: [0],
        thumb_file_ids: [reserved.file_id],
      }),
    });
    const signJson = await signRes.json();
    assert.equal(signRes.status, 200, `POST /v2/sign failed: ${JSON.stringify(signJson)}`);

    const cdnChunkRes = await fetch(signJson.urls["0"].url);
    assert.equal(cdnChunkRes.status, 200);
    const downloadedChunk = Buffer.from(await cdnChunkRes.arrayBuffer());
    assert.deepEqual(downloadedChunk, samplePayload);

    const thumbEntry = signJson.thumbs[reserved.file_id];
    const cdnThumbRes = await fetch(thumbEntry.url, {
      headers: {
        Range: `bytes=${thumbEntry.pack_offset}-${thumbEntry.pack_offset + thumbEntry.stored_size - 1}`,
      },
    });
    assert.equal(cdnThumbRes.status, 206);
    const downloadedThumb = Buffer.from(await cdnThumbRes.arrayBuffer());
    assert.deepEqual(downloadedThumb, thumbBytes);
    console.log("5. Live CDN 302 signing & HTTP 206 Range slicing verified");

    // 6. Test recursive trash, orphaned single-file restore, and empty_vault_trash
    const trashRes = await sbRest(serviceKey, "/rest/v1/rpc/trash_folder_recursive", {
      method: "POST",
      userJwt: jwt,
      body: { p_folder_id: f1.data.folder_id },
    });
    assert.equal(trashRes.status, 204);

    // Restore only Dune.mkv while Movies stays trashed -> must re-home to Root (folder_id = null)
    const restoreRes = await sbRest(serviceKey, "/rest/v1/rpc/restore_vault_items", {
      method: "POST",
      userJwt: jwt,
      body: { p_folder_ids: null, p_file_ids: [reserved.file_id] },
    });
    assert.equal(restoreRes.status, 204);

    const fileCheck = await sbRest(serviceKey, `/rest/v1/vault_files?file_id=eq.${reserved.file_id}`, {
      userJwt: jwt,
    });
    assert.equal(fileCheck.data[0].state, "ACTIVE");
    assert.equal(fileCheck.data[0].folder_id, null, "Orphaned file restore must re-home to Root");

    const emptyRes = await sbRest(serviceKey, "/rest/v1/rpc/empty_vault_trash", {
      method: "POST",
      userJwt: jwt,
    });
    assert.equal(emptyRes.status, 200);
    assert.equal(emptyRes.data, smallFileBytes.length);
    console.log("6. Recursive trash, orphaned restore, and empty_vault_trash verified");
  } finally {
    // Cleanup ephemeral GitHub assets & Supabase test user
    for (const a of createdAssets) {
      const rel = await sbRest(serviceKey, `/rest/v1/storage_releases?release_pk=eq.${a.releasePk}&select=shard_key`);
      const shardKey = rel.data?.[0]?.shard_key;
      if (shardKey) {
        await fetch(`https://api.github.com/repos/${shardKey}/releases/assets/${a.assetId}`, {
          method: "DELETE",
          headers: { Authorization: `Bearer ${ghPat}`, "User-Agent": "streamify-vault-smoke" },
        });
      }
    }
    if (userId) {
      await sbRest(serviceKey, `/auth/v1/admin/users/${userId}`, { method: "DELETE" });
    }
    // Reset storage_releases asset_count for clean smoke-test state via Management SQL
    await fetch(`https://api.supabase.com/v1/projects/${projectRef}/database/query`, {
      method: "POST",
      headers: { Authorization: `Bearer ${sbPat}`, "Content-Type": "application/json" },
      body: JSON.stringify({
        query: "UPDATE public.storage_releases SET asset_count = GREATEST(0, (SELECT COUNT(*) FROM public.vault_chunks c WHERE c.release_pk = storage_releases.release_pk));",
      }),
    });
  }

  console.log("ALL LIVE PHASE 1 SMOKE CHECKS PASSED!");
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
