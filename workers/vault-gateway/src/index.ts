import { JwtAuthError, verifySupabaseJwt } from "./auth/jwt";
import { ReleaseSlotCoordinator, type SlotLease } from "./coordinator/release-slot-coordinator";
import { GitHubReleaseDriver, GitHubStorageError } from "./drivers/github-release";
import { SupabaseGatewayClient, SupabaseRpcError } from "./supabase/postgrest";
import type {
  Env,
  PackManifestItem,
  ShardCredential,
  SignRequestBody,
  SignedUrlEntry,
  StorageDriver,
} from "./types";

const MAX_CHUNK_BYTES = 67_112_960; // 64 MiB + 4,096 B (max framed ciphertext)
const MAX_SIGN_BATCH = 8;
const MAX_THUMB_BATCH = 32;

export interface GatewayDeps {
  fetcher?: typeof fetch;
  driver?: StorageDriver;
}

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json",
      "Cache-Control": "no-store",
    },
  });
}

async function sha256ShortHex(input: string): Promise<string> {
  const bytes = new TextEncoder().encode(input);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest.slice(0, 8)))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

export function loadShardPool(env: Env): ShardCredential[] {
  const activeKeys = (env.ACTIVE_SHARD_KEYS || "")
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);

  if (env.GH_STORAGE_CONFIG_JSON) {
    const parsed = JSON.parse(env.GH_STORAGE_CONFIG_JSON) as ShardCredential[];
    const filtered = activeKeys.length > 0 ? parsed.filter((s) => activeKeys.includes(s.shard_key)) : parsed;
    if (filtered.length > 0) return filtered;
  }

  if (env.GH_VAULT_PAT && activeKeys.length > 0) {
    return activeKeys.map((shard_key) => ({ shard_key, token: env.GH_VAULT_PAT! }));
  }

  throw new Error("No active GitHub storage shards configured");
}

function pickShard(pool: ShardCredential[], seed: string): ShardCredential {
  let hash = 2166136261;
  for (let i = 0; i < seed.length; i++) {
    hash ^= seed.charCodeAt(i);
    hash = Math.imul(hash, 16777619);
  }
  const idx = (hash >>> 0) % pool.length;
  return pool[idx]!;
}

function findShard(pool: ShardCredential[], shardKey: string): ShardCredential {
  const hit = pool.find((s) => s.shard_key === shardKey);
  if (hit) return hit;
  // Fallback for reads when an older shard was removed from ACTIVE_SHARD_KEYS
  if (pool[0]) {
    return { shard_key: shardKey, token: pool[0].token };
  }
  throw new Error(`Shard credential missing for ${shardKey}`);
}

function decodePackManifest(rawHeader: string | null, contentLength: number): PackManifestItem[] {
  if (!rawHeader) {
    throw new Error("Missing X-Pack-Manifest header");
  }
  const jsonText = rawHeader.trim().startsWith("[")
    ? rawHeader
    : new TextDecoder().decode(Uint8Array.from(atob(rawHeader.trim()), (c) => c.charCodeAt(0)));
  const items = JSON.parse(jsonText) as PackManifestItem[];
  if (!Array.isArray(items) || items.length === 0 || items.length > 500) {
    throw new Error("Pack manifest must contain 1..500 items");
  }
  for (const item of items) {
    if (
      typeof item.pack_offset !== "number" ||
      typeof item.stored_size !== "number" ||
      item.pack_offset < 0 ||
      item.stored_size <= 0 ||
      item.pack_offset + item.stored_size > contentLength
    ) {
      throw new Error("Pack manifest item bounds exceed uploaded Content-Length");
    }
    if (item.kind !== "THUMB" && (!item.name || !item.wrapped_dek_b64 || !item.blake3_hex)) {
      throw new Error("Pack FILE item missing required metadata");
    }
    if (item.kind === "THUMB" && !item.file_id) {
      throw new Error("Pack THUMB item missing file_id");
    }
  }
  return items;
}

function parseContentLength(request: Request): number | Response {
  const raw = request.headers.get("content-length");
  if (!raw || !/^\d+$/.test(raw)) {
    return jsonResponse({ error: "Content-Length header is required" }, 411);
  }
  const len = Number(raw);
  if (len <= 0 || len > MAX_CHUNK_BYTES) {
    return jsonResponse({ error: `Payload size ${len} outside 1..${MAX_CHUNK_BYTES} bytes` }, 413);
  }
  if (!request.body) {
    return jsonResponse({ error: "Empty request body" }, 400);
  }
  return len;
}

async function withUploadSlot<T>(
  env: Env,
  pool: ShardCredential[],
  driver: StorageDriver,
  sb: SupabaseGatewayClient,
  seed: string,
  fn: (ctx: { shard: ShardCredential; releasePk: number; remoteReleaseId: string; releaseTag: string }) => Promise<T>,
): Promise<T> {
  if (env.SLOT_COORDINATOR) {
    const stub = env.SLOT_COORDINATOR.get(env.SLOT_COORDINATOR.idFromName("global-v3-pool"));
    const acqRes = await stub.fetch("https://slot-coordinator/acquire", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ pool }),
    });
    if (acqRes.status === 503) {
      throw new GitHubStorageError(429, "All org shards cooling down", null, acqRes.headers.get("retry-after") || "5");
    }
    if (!acqRes.ok) {
      throw new Error(`Slot coordinator acquire failed (${acqRes.status})`);
    }
    const { lease } = (await acqRes.json()) as { lease: SlotLease | null };
    if (!lease) {
      throw new GitHubStorageError(429, "All org shards cooling down", null, "5");
    }

    const shard = findShard(pool, lease.shardKey);
    try {
      const result = await fn({
        shard,
        releasePk: lease.releasePk,
        remoteReleaseId: lease.remoteReleaseId,
        releaseTag: lease.tagName,
      });
      await stub.fetch("https://slot-coordinator/confirm", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ slotId: lease.slotId }),
      });
      return result;
    } catch (err) {
      if (err instanceof GitHubStorageError) {
        await stub.fetch("https://slot-coordinator/fail", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            slotId: lease.slotId,
            status: err.status,
            retryAfterSec: err.retryAfterSec,
          }),
        });
      } else {
        await stub.fetch("https://slot-coordinator/release", {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ slotId: lease.slotId }),
        });
      }
      throw err;
    }
  }

  // Fallback for environments/tests without Durable Object binding
  const shard = pickShard(pool, seed);
  await driver.ensurePrivateShard(shard);

  const slot = await sb.getWritableRelease(shard.shard_key);
  let releasePk = slot.release_pk;
  let remoteReleaseId = slot.remote_release_id;
  let releaseTag = slot.tag_name ?? slot.needs_new_tag ?? "-";

  if (!releasePk || !remoteReleaseId) {
    const newTag = slot.needs_new_tag!;
    const ensured = await driver.ensureRelease(shard, newTag);
    remoteReleaseId = ensured.releaseId;
    releaseTag = ensured.tagName;
    releasePk = await sb.registerStorageRelease(driver.driverId, shard.shard_key, remoteReleaseId, releaseTag);
  }

  return fn({ shard, releasePk, remoteReleaseId, releaseTag });
}

export function createGatewayHandler(deps: GatewayDeps = {}) {
  const fetcher: typeof fetch = deps.fetcher ?? ((input, init) => fetch(input, init));
  const driver: StorageDriver = deps.driver ?? new GitHubReleaseDriver(fetcher);

  return {
    async fetch(request: Request, env: Env): Promise<Response> {
      const startMs = Date.now();
      const reqId = crypto.randomUUID();
      const url = new URL(request.url);
      const path = url.pathname;

      let userHash = "anon";
      let shardKey = "-";
      let releaseTag = "-";
      let chunkIdxLog: number | string = "-";
      let ghStatus: number | string = "-";
      let rateRemaining: string | null = null;
      let retryAfterSec: string | null = null;
      let cacheHit = false;

      const logRequest = (status: number) => {
        console.log(
          JSON.stringify({
            req_id: reqId,
            user_hash: userHash,
            route: `${request.method} ${path}`,
            shard_key: shardKey,
            release_tag: releaseTag,
            chunk_idx: chunkIdxLog,
            gh_status: ghStatus,
            gh_ratelimit_remaining: rateRemaining,
            retry_after_sec: retryAfterSec,
            cache_hit: cacheHit,
            status,
            latency_ms: Date.now() - startMs,
          }),
        );
      };

      try {
        if (path === "/health" && request.method === "GET") {
          const pool = loadShardPool(env);
          const res = jsonResponse({
            ok: true,
            driver: driver.driverId,
            readOnly: env.VAULT_READ_ONLY === "1",
            activeShards: pool.map((s) => s.shard_key),
          });
          logRequest(200);
          return res;
        }

        const user = await verifySupabaseJwt(request.headers.get("authorization"), env, fetcher);
        userHash = await sha256ShortHex(user.sub);
        const sb = new SupabaseGatewayClient(env, fetcher);
        const pool = loadShardPool(env);

        // ------------------------------------------------------------------
        // PUT /v2/ingest/chunk
        // ------------------------------------------------------------------
        if (path === "/v2/ingest/chunk" && request.method === "PUT") {
          if (env.VAULT_READ_ONLY === "1") {
            logRequest(503);
            return jsonResponse({ error: "Vault is currently in read-only maintenance mode" }, 503);
          }

          const lenOrRes = parseContentLength(request);
          if (lenOrRes instanceof Response) {
            logRequest(lenOrRes.status);
            return lenOrRes;
          }
          const contentLength = lenOrRes;

          const fileId = url.searchParams.get("file_id") || request.headers.get("x-vault-file-id");
          const versionRaw = url.searchParams.get("version") || request.headers.get("x-vault-version") || "1";
          const chunkIdxRaw = url.searchParams.get("chunk_index") || request.headers.get("x-vault-chunk-index");
          const plainSizeRaw = url.searchParams.get("plain_size") || request.headers.get("x-vault-plain-size");
          const blake3Hex = url.searchParams.get("blake3_hex") || request.headers.get("x-vault-blake3");
          const attemptUlid =
            url.searchParams.get("attempt_ulid") || request.headers.get("x-vault-attempt") || crypto.randomUUID().slice(0, 8);

          const version = Number(versionRaw);
          const chunkIndex = Number(chunkIdxRaw);
          const plainSize = Number(plainSizeRaw);
          chunkIdxLog = Number.isInteger(chunkIndex) ? chunkIndex : "-";

          if (
            !fileId ||
            !blake3Hex ||
            !Number.isInteger(version) ||
            version < 1 ||
            !Number.isInteger(chunkIndex) ||
            chunkIndex < 0 ||
            !Number.isInteger(plainSize) ||
            plainSize < 0
          ) {
            logRequest(400);
            return jsonResponse({ error: "Missing or invalid chunk upload metadata" }, 400);
          }

          return await withUploadSlot(
            env,
            pool,
            driver,
            sb,
            `${user.sub}:${fileId}:${chunkIndex}`,
            async ({ shard, releasePk, remoteReleaseId, releaseTag: activeTag }) => {
              shardKey = shard.shard_key;
              releaseTag = activeTag;

              const assetName = `${fileId}_${version}_${chunkIndex}_${attemptUlid}.bin`;
              const uploaded = await driver.uploadAssetZeroCopy(
                shard,
                remoteReleaseId,
                assetName,
                contentLength,
                request.body!,
              );
              ghStatus = uploaded.ghStatus;
              rateRemaining = uploaded.rateRemaining;

              await sb.confirmChunkUpload({
                userId: user.sub,
                fileId,
                version,
                chunkIndex,
                releasePk,
                remoteAssetId: uploaded.assetId,
                plainSize,
                storedSize: contentLength,
                blake3Hex,
              });

              logRequest(201);
              return jsonResponse(
                {
                  file_id: fileId,
                  version,
                  chunk_index: chunkIndex,
                  release_pk: releasePk,
                  remote_asset_id: uploaded.assetId,
                  stored_size: contentLength,
                },
                201,
              );
            },
          );
        }

        // ------------------------------------------------------------------
        // PUT /v2/ingest/pack
        // ------------------------------------------------------------------
        if (path === "/v2/ingest/pack" && request.method === "PUT") {
          if (env.VAULT_READ_ONLY === "1") {
            logRequest(503);
            return jsonResponse({ error: "Vault is currently in read-only maintenance mode" }, 503);
          }

          const lenOrRes = parseContentLength(request);
          if (lenOrRes instanceof Response) {
            logRequest(lenOrRes.status);
            return lenOrRes;
          }
          const contentLength = lenOrRes;

          let items: PackManifestItem[];
          try {
            items = decodePackManifest(request.headers.get("x-pack-manifest"), contentLength);
          } catch (e) {
            logRequest(400);
            return jsonResponse({ error: e instanceof Error ? e.message : "Invalid pack manifest" }, 400);
          }

          const attemptUlid = request.headers.get("x-vault-attempt") || crypto.randomUUID().slice(0, 8);
          return await withUploadSlot(
            env,
            pool,
            driver,
            sb,
            `${user.sub}:pack:${attemptUlid}`,
            async ({ shard, releasePk, remoteReleaseId, releaseTag: activeTag }) => {
              shardKey = shard.shard_key;
              releaseTag = activeTag;

              const assetName = `pack_${userHash}_${attemptUlid}.bin`;
              const uploaded = await driver.uploadAssetZeroCopy(
                shard,
                remoteReleaseId,
                assetName,
                contentLength,
                request.body!,
              );
              ghStatus = uploaded.ghStatus;
              rateRemaining = uploaded.rateRemaining;

              const committed = await sb.commitPackArena({
                userId: user.sub,
                releasePk,
                remoteAssetId: uploaded.assetId,
                items,
              });

              logRequest(201);
              return jsonResponse({ release_pk: releasePk, ...committed }, 201);
            },
          );
        }

        // ------------------------------------------------------------------
        // POST /v2/sign
        // ------------------------------------------------------------------
        if (path === "/v2/sign" && request.method === "POST") {
          const body = (await request.json()) as SignRequestBody;
          const indices = Array.isArray(body.chunk_indices) ? [...new Set(body.chunk_indices)] : [];
          const thumbIds = Array.isArray(body.thumb_file_ids) ? [...new Set(body.thumb_file_ids)] : [];

          if ((!body.file_id && thumbIds.length === 0) || indices.length > MAX_SIGN_BATCH || thumbIds.length > MAX_THUMB_BATCH) {
            logRequest(400);
            return jsonResponse(
              { error: `file_id or thumb_file_ids (max ${MAX_THUMB_BATCH}) required; chunk_indices max ${MAX_SIGN_BATCH}` },
              400,
            );
          }

          // Batch thumbnail hydration path (deduplicates backing pack assets)
          let thumbs: Record<string, SignedUrlEntry> | undefined;
          if (thumbIds.length > 0) {
            const thumbFiles = await sb.getThumbFilesForUser(thumbIds, user.sub);
            const assetSignCache = new Map<string, { url: string; expiresAt: number; cacheHit: boolean }>();
            thumbs = {};

            for (const tf of thumbFiles) {
              if (!tf.thumb_release_pk || !tf.thumb_asset_id) continue;
              const cacheKey = `${tf.thumb_release_pk}:${tf.thumb_asset_id}`;
              let signed = assetSignCache.get(cacheKey);
              if (!signed) {
                const rel = await sb.getReleaseShardByPk(tf.thumb_release_pk);
                if (!rel) continue;
                const shard = findShard(pool, rel.shard_key);
                shardKey = shard.shard_key;
                const resSign = await driver.resolveSignedAssetUrl(shard, userHash, tf.thumb_asset_id);
                ghStatus = resSign.ghStatus;
                rateRemaining = resSign.rateRemaining;
                cacheHit = cacheHit || resSign.cacheHit;
                signed = { url: resSign.url, expiresAt: resSign.expiresAt, cacheHit: resSign.cacheHit };
                assetSignCache.set(cacheKey, signed);
              }
              thumbs[tf.file_id] = {
                url: signed.url,
                pack_offset: tf.thumb_pack_offset ?? 0,
                stored_size: tf.thumb_stored_size ?? 0,
                expires_at: signed.expiresAt,
                cache_hit: signed.cacheHit,
              };
            }

            if (!body.file_id) {
              logRequest(200);
              return jsonResponse({ thumbs }, 200);
            }
          }

          const fileRow = await sb.getFileForUser(body.file_id!, user.sub);
          if (!fileRow || (fileRow.state !== "ACTIVE" && fileRow.state !== "UPLOADING")) {
            logRequest(403);
            return jsonResponse({ error: "File not found or access denied" }, 403);
          }

          const targetVersion = body.version ?? fileRow.version;
          const urls: Record<string, SignedUrlEntry> = {};

          if (indices.length > 0) {
            chunkIdxLog = indices.join(",");
            const chunks = await sb.getChunksForSigning(fileRow.file_id, targetVersion, indices);
            for (const c of chunks) {
              const shard = findShard(pool, c.storage_releases.shard_key);
              shardKey = shard.shard_key;
              const signed = await driver.resolveSignedAssetUrl(shard, userHash, c.remote_asset_id);
              ghStatus = signed.ghStatus;
              rateRemaining = signed.rateRemaining;
              cacheHit = cacheHit || signed.cacheHit;
              urls[String(c.chunk_index)] = {
                url: signed.url,
                pack_offset: c.pack_offset,
                stored_size: c.stored_size,
                expires_at: signed.expiresAt,
                cache_hit: signed.cacheHit,
              };
            }
          }

          let thumb: SignedUrlEntry | null = null;
          if (body.include_thumb && fileRow.thumb_release_pk && fileRow.thumb_asset_id) {
            const rel = await sb.getReleaseShardByPk(fileRow.thumb_release_pk);
            if (rel) {
              const shard = findShard(pool, rel.shard_key);
              const signed = await driver.resolveSignedAssetUrl(shard, userHash, fileRow.thumb_asset_id);
              ghStatus = signed.ghStatus;
              rateRemaining = signed.rateRemaining;
              cacheHit = cacheHit || signed.cacheHit;
              thumb = {
                url: signed.url,
                pack_offset: fileRow.thumb_pack_offset ?? 0,
                stored_size: fileRow.thumb_stored_size ?? 0,
                expires_at: signed.expiresAt,
                cache_hit: signed.cacheHit,
              };
            }
          }

          logRequest(200);
          return jsonResponse({ file_id: fileRow.file_id, version: targetVersion, urls, thumb, thumbs }, 200);
        }

        logRequest(404);
        return jsonResponse({ error: "Not found" }, 404);
      } catch (err) {
        if (err instanceof JwtAuthError) {
          logRequest(err.status);
          return jsonResponse({ error: err.message }, err.status);
        }
        if (err instanceof GitHubStorageError) {
          ghStatus = err.status;
          rateRemaining = err.rateRemaining;
          retryAfterSec = err.retryAfterSec;
          const mappedStatus = err.status === 403 || err.status === 429 ? 503 : 502;
          logRequest(mappedStatus);
          return jsonResponse({ error: err.message }, mappedStatus);
        }
        if (err instanceof SupabaseRpcError) {
          const mappedStatus = err.status >= 400 && err.status < 500 ? err.status : 502;
          logRequest(mappedStatus);
          return jsonResponse({ error: err.message }, mappedStatus);
        }
        logRequest(500);
        return jsonResponse({ error: err instanceof Error ? err.message : "Internal gateway error" }, 500);
      }
    },
  };
}

export { ReleaseSlotCoordinator };

export default createGatewayHandler();
