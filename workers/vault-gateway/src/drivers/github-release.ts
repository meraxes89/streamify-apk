import type { ShardCredential, StorageDriver } from "../types";

export class GitHubStorageError extends Error {
  constructor(
    public readonly status: number,
    message: string,
    public readonly rateRemaining: string | null = null,
    public readonly retryAfterSec: string | null = null,
  ) {
    super(message);
  }
}

const privateShardVerified = new Set<string>();

export function resetGitHubDriverCachesForTest(): void {
  privateShardVerified.clear();
}

/**
 * Parses the `se=` expiry parameter from a GitHub pre-signed CDN URL.
 * Supports both ISO-8601 (`2026-12-14T15:01:00Z`) and Unix epoch seconds.
 */
export function parseSasExpirySeconds(signedUrl: string): number | null {
  try {
    const parsed = new URL(signedUrl);
    const se = parsed.searchParams.get("se");
    if (!se) return null;
    if (/^\d+$/.test(se)) {
      return Number(se);
    }
    const ms = Date.parse(se);
    return Number.isNaN(ms) ? null : Math.floor(ms / 1000);
  } catch {
    return null;
  }
}

/**
 * Clamps edge cache TTL strictly below GitHub's ~60s SAS URL lifetime.
 * Returns 0 when < 5s of safe life remain (skip caching).
 */
export function computeSafeCacheTtlSeconds(expiresAtSec: number | null, nowSec: number): number {
  if (!expiresAtSec) return 0;
  const remaining = expiresAtSec - nowSec - 10;
  if (remaining < 5) return 0;
  return Math.min(45, remaining);
}

export class GitHubReleaseDriver implements StorageDriver {
  readonly driverId = "gh_release" as const;

  constructor(
    private readonly fetcher: typeof fetch = (input, init) => fetch(input, init),
    private readonly edgeCache: Cache | null = typeof caches !== "undefined" ? caches.default : null,
  ) {}

  private apiHeaders(token: string, extra?: Record<string, string>): Record<string, string> {
    return {
      Authorization: `Bearer ${token}`,
      "User-Agent": "streamify-vault-gateway/3.0",
      Accept: "application/vnd.github+json",
      "X-GitHub-Api-Version": "2022-11-28",
      ...extra,
    };
  }

  async ensurePrivateShard(shard: ShardCredential): Promise<void> {
    if (privateShardVerified.has(shard.shard_key)) return;

    const res = await this.fetcher(`https://api.github.com/repos/${shard.shard_key}`, {
      headers: this.apiHeaders(shard.token),
    });
    if (!res.ok) {
      throw new GitHubStorageError(
        res.status,
        `Failed to inspect shard repo ${shard.shard_key} (${res.status})`,
        res.headers.get("x-ratelimit-remaining"),
        res.headers.get("retry-after"),
      );
    }
    const repo = (await res.json()) as { private?: boolean };
    if (repo.private !== true) {
      throw new GitHubStorageError(403, `Security violation: shard repo ${shard.shard_key} MUST be private`);
    }
    privateShardVerified.add(shard.shard_key);
  }

  async ensureRelease(shard: ShardCredential, tagName: string): Promise<{ releaseId: string; tagName: string }> {
    const createRes = await this.fetcher(`https://api.github.com/repos/${shard.shard_key}/releases`, {
      method: "POST",
      headers: this.apiHeaders(shard.token, { "Content-Type": "application/json" }),
      body: JSON.stringify({
        tag_name: tagName,
        name: `Vault Shard ${tagName}`,
        draft: false,
        prerelease: false,
        generate_release_notes: false,
      }),
    });

    if (createRes.ok) {
      const created = (await createRes.json()) as { id: number; tag_name: string };
      return { releaseId: String(created.id), tagName: created.tag_name };
    }

    // Idempotent adoption: another concurrent isolate created the same tag first
    if (createRes.status === 422) {
      const existingRes = await this.fetcher(
        `https://api.github.com/repos/${shard.shard_key}/releases/tags/${encodeURIComponent(tagName)}`,
        { headers: this.apiHeaders(shard.token) },
      );
      if (existingRes.ok) {
        const existing = (await existingRes.json()) as { id: number; tag_name: string };
        return { releaseId: String(existing.id), tagName: existing.tag_name };
      }
    }

    throw new GitHubStorageError(
      createRes.status,
      `Failed to create or adopt release ${tagName} on ${shard.shard_key}`,
      createRes.headers.get("x-ratelimit-remaining"),
      createRes.headers.get("retry-after"),
    );
  }

  async uploadAssetZeroCopy(
    shard: ShardCredential,
    releaseId: string,
    assetName: string,
    contentLength: number,
    body: ReadableStream<Uint8Array>,
  ): Promise<{ assetId: string; ghStatus: number; rateRemaining: string | null }> {
    const uploadUrl = `https://uploads.github.com/repos/${shard.shard_key}/releases/${releaseId}/assets?name=${encodeURIComponent(assetName)}`;

    let pipeStream: ReadableStream<Uint8Array> = body;
    if (typeof FixedLengthStream !== "undefined") {
      const { readable, writable } = new FixedLengthStream(contentLength);
      // Pipe asynchronously without blocking fetch initiation
      void body.pipeTo(writable).catch(() => {
        /* upstream abort handled by fetch failure */
      });
      pipeStream = readable;
    }

    const res = await this.fetcher(uploadUrl, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${shard.token}`,
        "User-Agent": "streamify-vault-gateway/3.0",
        Accept: "application/vnd.github+json",
        "Content-Type": "application/octet-stream",
        "Content-Length": String(contentLength),
      },
      body: pipeStream,
      // Required in Node 18+/Undici when passing ReadableStream body; harmless in Workers
      duplex: "half",
    } as RequestInit);

    const rateRemaining = res.headers.get("x-ratelimit-remaining");
    if (res.status === 422) {
      const existing = await this.findExistingReleaseAsset(shard, releaseId, assetName, contentLength);
      if (existing) {
        return {
          assetId: String(existing.id),
          ghStatus: 200,
          rateRemaining,
        };
      }
    }

    if (!res.ok) {
      const errText = await res.text();
      throw new GitHubStorageError(
        res.status,
        `GitHub asset upload failed (${res.status}): ${errText.slice(0, 300)}`,
        rateRemaining,
        res.headers.get("retry-after"),
      );
    }

    const asset = (await res.json()) as { id: number };
    return {
      assetId: String(asset.id),
      ghStatus: res.status,
      rateRemaining,
    };
  }

  private async findExistingReleaseAsset(
    shard: ShardCredential,
    releaseId: string,
    assetName: string,
    expectedSize: number,
  ): Promise<{ id: number; name: string; size: number } | null> {
    const listRes = await this.fetcher(
      `https://api.github.com/repos/${shard.shard_key}/releases/${releaseId}/assets?per_page=100`,
      { headers: this.apiHeaders(shard.token) },
    );
    if (!listRes.ok) return null;
    const assets = (await listRes.json()) as Array<{ id: number; name: string; size: number }>;
    return assets.find((a) => a.name === assetName && a.size === expectedSize) ?? null;
  }

  async resolveSignedAssetUrl(
    shard: ShardCredential,
    userHash: string,
    remoteAssetId: string,
    nowSec: number = Math.floor(Date.now() / 1000),
  ): Promise<{ url: string; expiresAt: number; cacheHit: boolean; ghStatus: number; rateRemaining: string | null }> {
    const cacheKey = new Request(`https://vault-cache.internal/v2/sign/${userHash}/${remoteAssetId}`);

    if (this.edgeCache) {
      const cached = await this.edgeCache.match(cacheKey);
      if (cached) {
        const data = (await cached.json()) as { url: string; expiresAt: number };
        if (data.expiresAt - nowSec >= 5) {
          return {
            url: data.url,
            expiresAt: data.expiresAt,
            cacheHit: true,
            ghStatus: 302,
            rateRemaining: null,
          };
        }
      }
    }

    const res = await this.fetcher(
      `https://api.github.com/repos/${shard.shard_key}/releases/assets/${encodeURIComponent(remoteAssetId)}`,
      {
        method: "GET",
        headers: this.apiHeaders(shard.token, { Accept: "application/octet-stream" }),
        redirect: "manual",
      },
    );

    const rateRemaining = res.headers.get("x-ratelimit-remaining");
    const location = res.headers.get("location");
    if ((res.status !== 302 && res.status !== 301) || !location) {
      throw new GitHubStorageError(
        res.status,
        `Expected 302 asset redirect from GitHub, got ${res.status}`,
        rateRemaining,
        res.headers.get("retry-after"),
      );
    }

    const parsedExpiry = parseSasExpirySeconds(location);
    const expiresAt = parsedExpiry ?? nowSec + 45;
    const ttl = computeSafeCacheTtlSeconds(parsedExpiry, nowSec);

    if (this.edgeCache && ttl >= 5) {
      const cacheRes = new Response(JSON.stringify({ url: location, expiresAt }), {
        headers: {
          "Content-Type": "application/json",
          "Cache-Control": `public, max-age=${ttl}`,
        },
      });
      await this.edgeCache.put(cacheKey, cacheRes);
    }

    return {
      url: location,
      expiresAt,
      cacheHit: false,
      ghStatus: res.status,
      rateRemaining,
    };
  }
}
