import { beforeEach, describe, expect, it } from "vitest";
import { resetJwtCachesForTest } from "../src/auth/jwt";
import {
  GitHubReleaseDriver,
  computeSafeCacheTtlSeconds,
  parseSasExpirySeconds,
  resetGitHubDriverCachesForTest,
} from "../src/drivers/github-release";
import { createGatewayHandler } from "../src/index";
import type { Env } from "../src/types";

const TEST_USER_ID = "11111111-2222-4333-8444-555555555555";
const TEST_FILE_ID = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee";

function toBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]!);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

async function generateTestEs256KeyAndJwt(overrides: Record<string, unknown> = {}) {
  const keyPair = (await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" },
    true,
    ["sign", "verify"],
  )) as CryptoKeyPair;
  const pubJwk = (await crypto.subtle.exportKey("jwk", keyPair.publicKey)) as JsonWebKey & {
    kid?: string;
    alg?: string;
  };
  pubJwk.kid = "test-kid-1";
  pubJwk.alg = "ES256";

  const now = Math.floor(Date.now() / 1000);
  const header = toBase64Url(new TextEncoder().encode(JSON.stringify({ alg: "ES256", kid: "test-kid-1", typ: "JWT" })));
  const payload = toBase64Url(
    new TextEncoder().encode(
      JSON.stringify({
        sub: TEST_USER_ID,
        aud: "authenticated",
        iss: "https://example.supabase.co/auth/v1",
        exp: now + 3600,
        ...overrides,
      }),
    ),
  );
  const signingInput = new TextEncoder().encode(`${header}.${payload}`);
  const sig = new Uint8Array(
    await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, keyPair.privateKey, signingInput),
  );
  return {
    jwt: `${header}.${payload}.${toBase64Url(sig)}`,
    jwks: { keys: [pubJwk] },
  };
}

function makeEnv(overrides: Partial<Env> = {}): Env {
  return {
    SUPABASE_URL: "https://example.supabase.co",
    SUPABASE_JWKS_URL: "https://example.supabase.co/auth/v1/.well-known/jwks.json",
    SUPABASE_SERVICE_ROLE_KEY: "service-role-secret",
    GH_VAULT_PAT: "test-token-placeholder",
    ACTIVE_SHARD_KEYS: "owner/shard-01",
    RELEASE_ASSET_SOFT_CAP: "940",
    VAULT_READ_ONLY: "0",
    ...overrides,
  };
}

class MemoryEdgeCache {
  private readonly store = new Map<string, { body: string; headers: Headers }>();
  async match(req: Request): Promise<Response | undefined> {
    const hit = this.store.get(req.url);
    return hit ? new Response(hit.body, { headers: hit.headers }) : undefined;
  }
  async put(req: Request, res: Response): Promise<void> {
    const body = await res.text();
    this.store.set(req.url, { body, headers: new Headers(res.headers) });
  }
}

describe("vault-gateway", () => {
  beforeEach(() => {
    resetJwtCachesForTest();
    resetGitHubDriverCachesForTest();
  });

  it("parses SAS se= expiry and clamps TTL safely below 60s lifetime", () => {
    const now = 1_765_000_000;
    const url60 = `https://objects.githubusercontent.com/blob?se=${new Date((now + 60) * 1000).toISOString()}`;
    const se60 = parseSasExpirySeconds(url60);
    expect(se60).toBe(now + 60);
    expect(computeSafeCacheTtlSeconds(se60, now)).toBe(45);

    const url20 = `https://objects.githubusercontent.com/blob?se=${now + 20}`;
    expect(computeSafeCacheTtlSeconds(parseSasExpirySeconds(url20), now)).toBe(10);

    const url12 = `https://objects.githubusercontent.com/blob?se=${now + 12}`;
    expect(computeSafeCacheTtlSeconds(parseSasExpirySeconds(url12), now)).toBe(0);
  });

  it("rejects missing, expired, or wrong-issuer JWTs with 401", async () => {
    const { jwks, jwt: expiredJwt } = await generateTestEs256KeyAndJwt({ exp: 1000 });
    const { jwt: badIssJwt } = await generateTestEs256KeyAndJwt({ iss: "https://evil.example/auth/v1" });
    const fetcher: typeof fetch = async (input) => {
      if (String(input).includes("jwks.json")) {
        return new Response(JSON.stringify(jwks), { status: 200 });
      }
      return new Response("unexpected", { status: 500 });
    };
    const gw = createGatewayHandler({ fetcher });
    const env = makeEnv();

    const r1 = await gw.fetch(new Request("https://gw.test/v2/sign", { method: "POST" }), env);
    expect(r1.status).toBe(401);

    const r2 = await gw.fetch(
      new Request("https://gw.test/v2/sign", {
        method: "POST",
        headers: { Authorization: `Bearer ${expiredJwt}` },
      }),
      env,
    );
    expect(r2.status).toBe(401);

    const r3 = await gw.fetch(
      new Request("https://gw.test/v2/sign", {
        method: "POST",
        headers: { Authorization: `Bearer ${badIssJwt}` },
      }),
      env,
    );
    expect(r3.status).toBe(401);
  });

  it("enforces VAULT_READ_ONLY kill switch and Content-Length limits", async () => {
    const { jwks, jwt } = await generateTestEs256KeyAndJwt();
    const fetcher: typeof fetch = async () => new Response(JSON.stringify(jwks), { status: 200 });
    const gw = createGatewayHandler({ fetcher });

    const roRes = await gw.fetch(
      new Request(`https://gw.test/v2/ingest/chunk?file_id=${TEST_FILE_ID}`, {
        method: "PUT",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Length": "10" },
        body: "0123456789",
      }),
      makeEnv({ VAULT_READ_ONLY: "1" }),
    );
    expect(roRes.status).toBe(503);

    const noLenRes = await gw.fetch(
      new Request(`https://gw.test/v2/ingest/chunk?file_id=${TEST_FILE_ID}`, {
        method: "PUT",
        headers: { Authorization: `Bearer ${jwt}` },
      }),
      makeEnv(),
    );
    expect(noLenRes.status).toBe(411);

    const tooBigRes = await gw.fetch(
      new Request(`https://gw.test/v2/ingest/chunk?file_id=${TEST_FILE_ID}`, {
        method: "PUT",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Length": "70000000" },
        body: "x",
      }),
      makeEnv(),
    );
    expect(tooBigRes.status).toBe(413);
  });

  it("performs two-phase chunk upload, adopts 422 release, and skips confirm on GitHub failure", async () => {
    const { jwks, jwt } = await generateTestEs256KeyAndJwt();
    let confirmCalls = 0;
    let failUpload = true;

    const fetcher: typeof fetch = async (input, init) => {
      const u = String(input);
      if (u.includes("jwks.json")) return new Response(JSON.stringify(jwks), { status: 200 });
      if (u.endsWith("/rpc/get_writable_release")) {
        return new Response(
          JSON.stringify([{ release_pk: null, remote_release_id: null, tag_name: null, asset_count: 0, needs_new_tag: "r-0001" }]),
          { status: 200 },
        );
      }
      if (u.endsWith("/releases") && init?.method === "POST") {
        // Simulate concurrent isolate creating r-0001 first
        return new Response(JSON.stringify({ message: "Validation Failed" }), { status: 422 });
      }
      if (u.endsWith("/releases/tags/r-0001")) {
        return new Response(JSON.stringify({ id: 9001, tag_name: "r-0001" }), { status: 200 });
      }
      if (u.endsWith("/rpc/register_storage_release")) {
        return new Response("42", { status: 200 });
      }
      if (u === "https://api.github.com/repos/owner/shard-01") {
        return new Response(JSON.stringify({ private: true }), { status: 200 });
      }
      if (u.startsWith("https://uploads.github.com/")) {
        if (failUpload) return new Response("upstream error", { status: 500 });
        return new Response(JSON.stringify({ id: 777111 }), { status: 201 });
      }
      if (u.endsWith("/rpc/confirm_chunk_upload_v3")) {
        confirmCalls++;
        return new Response(null, { status: 204 });
      }
      return new Response("not mocked: " + u, { status: 500 });
    };

    const gw = createGatewayHandler({ fetcher });
    const reqUrl = `https://gw.test/v2/ingest/chunk?file_id=${TEST_FILE_ID}&version=1&chunk_index=0&plain_size=4&blake3_hex=abcd`;

    // 1. GitHub fails -> confirm must NOT run
    const failRes = await gw.fetch(
      new Request(reqUrl, {
        method: "PUT",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Length": "4" },
        body: new Uint8Array([1, 2, 3, 4]),
      }),
      makeEnv(),
    );
    expect(failRes.status).toBe(502);
    expect(confirmCalls).toBe(0);

    // 2. Retry succeeds -> confirm runs once
    failUpload = false;
    const okRes = await gw.fetch(
      new Request(reqUrl, {
        method: "PUT",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Length": "4" },
        body: new Uint8Array([1, 2, 3, 4]),
      }),
      makeEnv(),
    );
    expect(okRes.status).toBe(201);
    const body = (await okRes.json()) as { remote_asset_id: string; release_pk: number };
    expect(body.remote_asset_id).toBe("777111");
    expect(body.release_pk).toBe(42);
    expect(confirmCalls).toBe(1);
  });

  it("validates pack manifest bounds and commits pack arena atomically", async () => {
    const { jwks, jwt } = await generateTestEs256KeyAndJwt();
    let committedItems = 0;

    const fetcher: typeof fetch = async (input) => {
      const u = String(input);
      if (u.includes("jwks.json")) return new Response(JSON.stringify(jwks), { status: 200 });
      if (u === "https://api.github.com/repos/owner/shard-01") {
        return new Response(JSON.stringify({ private: true }), { status: 200 });
      }
      if (u.endsWith("/rpc/get_writable_release")) {
        return new Response(
          JSON.stringify([{ release_pk: 7, remote_release_id: "9001", tag_name: "r-0001", asset_count: 10, needs_new_tag: null }]),
          { status: 200 },
        );
      }
      if (u.startsWith("https://uploads.github.com/")) {
        return new Response(JSON.stringify({ id: 888222 }), { status: 201 });
      }
      if (u.endsWith("/rpc/commit_pack_arena")) {
        committedItems = 2;
        return new Response(JSON.stringify({ added_files: 1, remote_asset_id: "888222" }), { status: 200 });
      }
      return new Response("unmocked", { status: 500 });
    };

    const gw = createGatewayHandler({ fetcher });

    // Out-of-bounds offset rejected with 400
    const badManifest = JSON.stringify([
      { kind: "FILE", name: "a.mp3", size_bytes: 5, mime_type: "audio/mpeg", media_category: "AUDIO", wrapped_dek_b64: "k", blake3_hex: "b", pack_offset: 8, stored_size: 5 },
    ]);
    const badRes = await gw.fetch(
      new Request("https://gw.test/v2/ingest/pack", {
        method: "PUT",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Length": "10", "X-Pack-Manifest": badManifest },
        body: new Uint8Array(10),
      }),
      makeEnv(),
    );
    expect(badRes.status).toBe(400);

    const goodManifest = JSON.stringify([
      { kind: "FILE", name: "a.mp3", size_bytes: 6, mime_type: "audio/mpeg", media_category: "AUDIO", wrapped_dek_b64: "k", blake3_hex: "b", pack_offset: 0, stored_size: 6 },
      { kind: "THUMB", file_id: TEST_FILE_ID, pack_offset: 6, stored_size: 4 },
    ]);
    const okRes = await gw.fetch(
      new Request("https://gw.test/v2/ingest/pack", {
        method: "PUT",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Length": "10", "X-Pack-Manifest": goodManifest },
        body: new Uint8Array(10),
      }),
      makeEnv(),
    );
    expect(okRes.status).toBe(201);
    expect(committedItems).toBe(2);
  });

  it("signs batch thumbnails with asset deduplication and edge cache hits", async () => {
    const { jwks, jwt } = await generateTestEs256KeyAndJwt();
    let ghSignCalls = 0;
    const futureSe = new Date(Date.now() + 55_000).toISOString();

    const fetcher: typeof fetch = async (input) => {
      const u = String(input);
      if (u.includes("jwks.json")) return new Response(JSON.stringify(jwks), { status: 200 });
      if (u.includes("/rest/v1/vault_files")) {
        return new Response(
          JSON.stringify([
            { file_id: "f1", user_id: TEST_USER_ID, version: 1, state: "ACTIVE", thumb_release_pk: 7, thumb_asset_id: "999", thumb_pack_offset: 0, thumb_stored_size: 100 },
            { file_id: "f2", user_id: TEST_USER_ID, version: 1, state: "ACTIVE", thumb_release_pk: 7, thumb_asset_id: "999", thumb_pack_offset: 100, thumb_stored_size: 120 },
          ]),
          { status: 200 },
        );
      }
      if (u.includes("/rest/v1/storage_releases")) {
        return new Response(JSON.stringify([{ driver: "gh_release", shard_key: "owner/shard-01" }]), { status: 200 });
      }
      if (u.includes("/releases/assets/999")) {
        ghSignCalls++;
        return new Response(null, {
          status: 302,
          headers: { Location: `https://objects.githubusercontent.com/signed?se=${encodeURIComponent(futureSe)}` },
        });
      }
      return new Response("unmocked: " + u, { status: 500 });
    };

    const edgeCache = new MemoryEdgeCache() as unknown as Cache;
    const driver = new GitHubReleaseDriver(fetcher, edgeCache);
    const gw = createGatewayHandler({ fetcher, driver });

    const r1 = await gw.fetch(
      new Request("https://gw.test/v2/sign", {
        method: "POST",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({ thumb_file_ids: ["f1", "f2"] }),
      }),
      makeEnv(),
    );
    expect(r1.status).toBe(200);
    const d1 = (await r1.json()) as { thumbs: Record<string, { pack_offset: number; cache_hit: boolean }> };
    expect(ghSignCalls).toBe(1);
    expect(d1.thumbs.f1?.pack_offset).toBe(0);
    expect(d1.thumbs.f2?.pack_offset).toBe(100);
    expect(d1.thumbs.f1?.cache_hit).toBe(false);

    // Second request hits Edge Cache (0 GitHub API calls)
    const r2 = await gw.fetch(
      new Request("https://gw.test/v2/sign", {
        method: "POST",
        headers: { Authorization: `Bearer ${jwt}`, "Content-Type": "application/json" },
        body: JSON.stringify({ thumb_file_ids: ["f1"] }),
      }),
      makeEnv(),
    );
    expect(r2.status).toBe(200);
    const d2 = (await r2.json()) as { thumbs: Record<string, { cache_hit: boolean }> };
    expect(ghSignCalls).toBe(1);
    expect(d2.thumbs.f1?.cache_hit).toBe(true);
  });
});
