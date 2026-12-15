import { GitHubReleaseDriver } from "../drivers/github-release";
import { SupabaseGatewayClient } from "../supabase/postgrest";
import type { Env, ShardCredential, StorageDriver } from "../types";

export interface ReleaseRef {
  releasePk: number;
  remoteReleaseId: string;
  tagName: string;
}

export interface ShardHeadState {
  shardKey: string;
  inFlightCount: number;
  reservedCount: number;
  cooldownUntilMs: number;
  activeRelease: ReleaseRef | null;
  standbyRelease: ReleaseRef | null;
  prewarming: boolean;
}

export interface SlotLease {
  slotId: string;
  shardKey: string;
  releasePk: number;
  remoteReleaseId: string;
  tagName: string;
}

export interface SlotBackend {
  ensurePrivateShard(shard: ShardCredential): Promise<void>;
  getOrCreateActiveRelease(shard: ShardCredential): Promise<{ release: ReleaseRef; assetCount: number }>;
  createStandbyRelease(shard: ShardCredential, nextTagHint: string): Promise<ReleaseRef>;
}

interface ActiveLeaseRecord {
  shardKey: string;
  releasePk: number;
}

const DEFAULT_SOFT_CAP = 940;
const PREWARM_HEADROOM = 60; // 940 - 60 = 880 watermark
const DEFAULT_COOLDOWN_SEC = 45;

function parseNextTag(currentTag: string): string {
  const m = /^r-(\d+)$/.exec(currentTag.trim());
  if (!m) return `r-${Date.now()}`;
  const next = Number(m[1]) + 1;
  return `r-${String(next).padStart(4, "0")}`;
}

/**
 * In-memory / Durable-Object-backed slot pool state machine:
 * - Least-in-flight selection across healthy shards/orgs
 * - 880-asset background pre-warming and 940-asset zero-ms swap
 * - Per-shard/org circuit-breaker cooldown on 403/429/5xx
 */
export class SlotPoolEngine {
  private readonly heads = new Map<string, ShardHeadState>();
  private readonly activeLeases = new Map<string, ActiveLeaseRecord>();

  constructor(
    private readonly backend: SlotBackend,
    private readonly softCap: number = DEFAULT_SOFT_CAP,
    private readonly prewarmWatermark: number = Math.max(1, softCap - PREWARM_HEADROOM),
    private readonly nowMs: () => number = () => Date.now(),
    private readonly scheduleBg: (p: Promise<void>) => void = (p) => {
      void p.catch(() => {});
    },
  ) {}

  restoreHeads(saved: ShardHeadState[]): void {
    for (const item of saved) {
      this.heads.set(item.shardKey, {
        ...item,
        inFlightCount: 0, // previous isolate died/restarted; reset stale in-flight
        prewarming: false,
      });
    }
  }

  snapshotHeads(): ShardHeadState[] {
    return Array.from(this.heads.values()).map((h) => ({ ...h }));
  }

  private ensureHead(shardKey: string): ShardHeadState {
    let head = this.heads.get(shardKey);
    if (!head) {
      head = {
        shardKey,
        inFlightCount: 0,
        reservedCount: 0,
        cooldownUntilMs: 0,
        activeRelease: null,
        standbyRelease: null,
        prewarming: false,
      };
      this.heads.set(shardKey, head);
    }
    return head;
  }

  async acquireSlot(pool: ShardCredential[]): Promise<SlotLease | null> {
    if (pool.length === 0) return null;
    const now = this.nowMs();

    const candidates = pool
      .map((cred) => ({ cred, head: this.ensureHead(cred.shard_key) }))
      .filter(({ head }) => head.cooldownUntilMs <= now);

    if (candidates.length === 0) {
      return null;
    }

    candidates.sort((a, b) => {
      if (a.head.inFlightCount !== b.head.inFlightCount) {
        return a.head.inFlightCount - b.head.inFlightCount;
      }
      return a.head.reservedCount - b.head.reservedCount;
    });

    const chosen = candidates[0]!;
    const head = chosen.head;

    await this.backend.ensurePrivateShard(chosen.cred);

    if (head.activeRelease && head.reservedCount >= this.softCap) {
      if (head.standbyRelease) {
        head.activeRelease = head.standbyRelease;
        head.standbyRelease = null;
        head.reservedCount = 0;
      } else {
        head.activeRelease = null;
        head.reservedCount = 0;
      }
    }

    if (!head.activeRelease) {
      const loaded = await this.backend.getOrCreateActiveRelease(chosen.cred);
      head.activeRelease = loaded.release;
      head.reservedCount = Math.max(head.reservedCount, loaded.assetCount);
    }

    head.inFlightCount += 1;
    head.reservedCount += 1;

    if (
      head.reservedCount >= this.prewarmWatermark &&
      !head.standbyRelease &&
      !head.prewarming &&
      head.activeRelease
    ) {
      head.prewarming = true;
      const nextTag = parseNextTag(head.activeRelease.tagName);
      this.scheduleBg(
        this.backend
          .createStandbyRelease(chosen.cred, nextTag)
          .then((standby) => {
            head.standbyRelease = standby;
          })
          .catch(() => {})
          .finally(() => {
            head.prewarming = false;
          }),
      );
    }

    const slotId = crypto.randomUUID();
    this.activeLeases.set(slotId, {
      shardKey: chosen.cred.shard_key,
      releasePk: head.activeRelease.releasePk,
    });

    return {
      slotId,
      shardKey: chosen.cred.shard_key,
      releasePk: head.activeRelease.releasePk,
      remoteReleaseId: head.activeRelease.remoteReleaseId,
      tagName: head.activeRelease.tagName,
    };
  }

  confirmSlot(slotId: string): void {
    const lease = this.activeLeases.get(slotId);
    if (!lease) return;
    this.activeLeases.delete(slotId);
    const head = this.heads.get(lease.shardKey);
    if (!head) return;
    head.inFlightCount = Math.max(0, head.inFlightCount - 1);
  }

  releaseUnusedSlot(slotId: string): void {
    const lease = this.activeLeases.get(slotId);
    if (!lease) return;
    this.activeLeases.delete(slotId);
    const head = this.heads.get(lease.shardKey);
    if (!head) return;
    head.inFlightCount = Math.max(0, head.inFlightCount - 1);
    if (head.activeRelease?.releasePk === lease.releasePk) {
      head.reservedCount = Math.max(0, head.reservedCount - 1);
    }
  }

  reportFailure(slotId: string, status: number, retryAfterSec?: string | null): void {
    const lease = this.activeLeases.get(slotId);
    if (!lease) return;
    this.activeLeases.delete(slotId);
    const head = this.heads.get(lease.shardKey);
    if (!head) return;
    head.inFlightCount = Math.max(0, head.inFlightCount - 1);
    if (head.activeRelease?.releasePk === lease.releasePk) {
      head.reservedCount = Math.max(0, head.reservedCount - 1);
    }
    if (status === 403 || status === 429 || status >= 500) {
      const parsedRetry = retryAfterSec && /^\d+$/.test(retryAfterSec) ? Number(retryAfterSec) : DEFAULT_COOLDOWN_SEC;
      const clampedSec = Math.min(300, Math.max(5, parsedRetry));
      head.cooldownUntilMs = this.nowMs() + clampedSec * 1000;
    }
  }
}

function createBackend(env: Env, driver: StorageDriver): SlotBackend {
  const sb = new SupabaseGatewayClient(env, (input, init) => fetch(input, init));
  return {
    ensurePrivateShard: (shard) => driver.ensurePrivateShard(shard),
    async getOrCreateActiveRelease(shard) {
      const slot = await sb.getWritableRelease(shard.shard_key);
      if (slot.release_pk && slot.remote_release_id && slot.tag_name) {
        return {
          release: {
            releasePk: slot.release_pk,
            remoteReleaseId: slot.remote_release_id,
            tagName: slot.tag_name,
          },
          assetCount: slot.asset_count,
        };
      }
      const newTag = slot.needs_new_tag || "r-0001";
      const ensured = await driver.ensureRelease(shard, newTag);
      const releasePk = await sb.registerStorageRelease(driver.driverId, shard.shard_key, ensured.releaseId, ensured.tagName);
      return {
        release: {
          releasePk,
          remoteReleaseId: ensured.releaseId,
          tagName: ensured.tagName,
        },
        assetCount: 0,
      };
    },
    async createStandbyRelease(shard, nextTagHint) {
      const ensured = await driver.ensureRelease(shard, nextTagHint);
      const releasePk = await sb.registerStorageRelease(driver.driverId, shard.shard_key, ensured.releaseId, ensured.tagName);
      return {
        releasePk,
        remoteReleaseId: ensured.releaseId,
        tagName: ensured.tagName,
      };
    },
  };
}

/**
 * Cloudflare Durable Object coordinating upload slots across all active GitHub release heads.
 */
export class ReleaseSlotCoordinator {
  private engine: SlotPoolEngine | null = null;

  constructor(
    private readonly ctx: DurableObjectState,
    private readonly env: Env,
  ) {}

  private async ensureEngine(): Promise<SlotPoolEngine> {
    if (this.engine) return this.engine;
    const driver = new GitHubReleaseDriver();
    const softCap = Number(this.env.RELEASE_ASSET_SOFT_CAP || DEFAULT_SOFT_CAP);
    const engine = new SlotPoolEngine(
      createBackend(this.env, driver),
      Number.isFinite(softCap) && softCap > 0 ? softCap : DEFAULT_SOFT_CAP,
      undefined,
      () => Date.now(),
      (p) => this.ctx.waitUntil(p),
    );
    const saved = await this.ctx.storage.get<ShardHeadState[]>("heads");
    if (saved && Array.isArray(saved)) {
      engine.restoreHeads(saved);
    }
    this.engine = engine;
    return engine;
  }

  private async persist(engine: SlotPoolEngine): Promise<void> {
    await this.ctx.storage.put("heads", engine.snapshotHeads());
  }

  async fetch(request: Request): Promise<Response> {
    const url = new URL(request.url);
    const engine = await this.ensureEngine();

    if (url.pathname === "/acquire" && request.method === "POST") {
      const { pool } = (await request.json()) as { pool: ShardCredential[] };
      const lease = await engine.acquireSlot(pool);
      await this.persist(engine);
      if (!lease) {
        return new Response(JSON.stringify({ lease: null }), {
          status: 503,
          headers: { "Content-Type": "application/json", "Retry-After": "5" },
        });
      }
      return new Response(JSON.stringify({ lease }), {
        status: 200,
        headers: { "Content-Type": "application/json" },
      });
    }

    if (url.pathname === "/confirm" && request.method === "POST") {
      const { slotId } = (await request.json()) as { slotId: string };
      engine.confirmSlot(slotId);
      await this.persist(engine);
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    }

    if (url.pathname === "/release" && request.method === "POST") {
      const { slotId } = (await request.json()) as { slotId: string };
      engine.releaseUnusedSlot(slotId);
      await this.persist(engine);
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    }

    if (url.pathname === "/fail" && request.method === "POST") {
      const { slotId, status, retryAfterSec } = (await request.json()) as {
        slotId: string;
        status: number;
        retryAfterSec?: string | null;
      };
      engine.reportFailure(slotId, status, retryAfterSec);
      await this.persist(engine);
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    }

    return new Response("Not found", { status: 404 });
  }
}
