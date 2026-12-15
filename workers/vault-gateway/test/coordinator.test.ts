import { describe, expect, it } from "vitest";
import { SlotPoolEngine, type SlotBackend } from "../src/coordinator/release-slot-coordinator";
import { GitHubReleaseDriver, resetGitHubDriverCachesForTest } from "../src/drivers/github-release";
import type { ShardCredential } from "../src/types";

const SHARDS: ShardCredential[] = [
  { shard_key: "org1/shard-01", token: "tok1" },
  { shard_key: "org2/shard-02", token: "tok2" },
  { shard_key: "org3/shard-03", token: "tok3" },
];

describe("ReleaseSlotCoordinator / SlotPoolEngine", () => {
  it("balances concurrent acquires across shards using least-in-flight selection", async () => {
    let nextPk = 1;
    const backend: SlotBackend = {
      async ensurePrivateShard() {},
      async getOrCreateActiveRelease(shard) {
        const pk = nextPk++;
        return {
          release: { releasePk: pk, remoteReleaseId: `rel-${pk}`, tagName: "r-0001" },
          assetCount: 0,
        };
      },
      async createStandbyRelease(shard, nextTagHint) {
        const pk = nextPk++;
        return { releasePk: pk, remoteReleaseId: `rel-${pk}`, tagName: nextTagHint };
      },
    };

    const engine = new SlotPoolEngine(backend, 940, 880);
    const l1 = await engine.acquireSlot(SHARDS);
    const l2 = await engine.acquireSlot(SHARDS);
    const l3 = await engine.acquireSlot(SHARDS);

    expect(new Set([l1?.shardKey, l2?.shardKey, l3?.shardKey]).size).toBe(3);

    // Confirm l2 -> shard2 now has 0 inFlight while others have 1
    engine.confirmSlot(l2!.slotId);
    const l4 = await engine.acquireSlot(SHARDS);
    expect(l4?.shardKey).toBe(l2?.shardKey);
  });

  it("pre-warms standby release at 880 watermark and swaps at 940 in 0ms", async () => {
    const bgTasks: Promise<void>[] = [];
    let standbyCalls = 0;
    const backend: SlotBackend = {
      async ensurePrivateShard() {},
      async getOrCreateActiveRelease() {
        return {
          release: { releasePk: 10, remoteReleaseId: "rel-10", tagName: "r-0001" },
          assetCount: 879,
        };
      },
      async createStandbyRelease(_shard, nextTagHint) {
        standbyCalls++;
        expect(nextTagHint).toBe("r-0002");
        return { releasePk: 11, remoteReleaseId: "rel-11", tagName: "r-0002" };
      },
    };

    const singleShard = [SHARDS[0]!];
    const engine = new SlotPoolEngine(backend, 882, 880, () => Date.now(), (p) => {
      bgTasks.push(p);
    });

    // 879 -> 880 triggers pre-warm
    const s1 = await engine.acquireSlot(singleShard);
    expect(s1?.tagName).toBe("r-0001");
    await Promise.all(bgTasks);
    expect(standbyCalls).toBe(1);

    // 881, 882 still on r-0001
    const s2 = await engine.acquireSlot(singleShard);
    const s3 = await engine.acquireSlot(singleShard);
    expect(s2?.tagName).toBe("r-0001");
    expect(s3?.tagName).toBe("r-0001");

    // 883 (>= softCap 882) swaps immediately to pre-warmed r-0002
    const s4 = await engine.acquireSlot(singleShard);
    expect(s4?.tagName).toBe("r-0002");
    expect(s4?.releasePk).toBe(11);
  });

  it("applies circuit-breaker cooldown on 429/403 and shifts traffic to healthy orgs", async () => {
    let now = 1_000_000;
    let nextPk = 1;
    const backend: SlotBackend = {
      async ensurePrivateShard() {},
      async getOrCreateActiveRelease() {
        const pk = nextPk++;
        return { release: { releasePk: pk, remoteReleaseId: `rel-${pk}`, tagName: "r-0001" }, assetCount: 0 };
      },
      async createStandbyRelease(_s, tag) {
        const pk = nextPk++;
        return { releasePk: pk, remoteReleaseId: `rel-${pk}`, tagName: tag };
      },
    };

    const engine = new SlotPoolEngine(backend, 940, 880, () => now);
    const l1 = await engine.acquireSlot(SHARDS);
    expect(l1).not.toBeNull();
    engine.reportFailure(l1!.slotId, 429, "30");

    // Next 4 acquires should never pick the cooled-down shard
    for (let i = 0; i < 4; i++) {
      const next = await engine.acquireSlot(SHARDS);
      expect(next).not.toBeNull();
      expect(next!.shardKey).not.toBe(l1!.shardKey);
      engine.confirmSlot(next!.slotId);
    }

    // Advance past 30s cooldown -> shard becomes eligible again
    now += 31_000;
    const poolWithOnlyFirst = [SHARDS.find((s) => s.shard_key === l1!.shardKey)!];
    const recovered = await engine.acquireSlot(poolWithOnlyFirst);
    expect(recovered?.shardKey).toBe(l1!.shardKey);
  });

  it("recovers idempotently from GitHub 422 already_exists when asset size matches", async () => {
    resetGitHubDriverCachesForTest();
    const fetcher: typeof fetch = async (input) => {
      const u = String(input);
      if (u.startsWith("https://uploads.github.com/")) {
        return new Response(JSON.stringify({ message: "Validation Failed", errors: [{ code: "already_exists" }] }), {
          status: 422,
        });
      }
      if (u.endsWith("/releases/9001/assets?per_page=100")) {
        return new Response(JSON.stringify([{ id: 555777, name: "f1_1_0_abc.bin", size: 4 }]), { status: 200 });
      }
      return new Response("unmocked", { status: 500 });
    };

    const driver = new GitHubReleaseDriver(fetcher, null);
    const body = new ReadableStream<Uint8Array>({
      start(c) {
        c.enqueue(new Uint8Array([1, 2, 3, 4]));
        c.close();
      },
    });
    const res = await driver.uploadAssetZeroCopy(SHARDS[0]!, "9001", "f1_1_0_abc.bin", 4, body);
    expect(res.assetId).toBe("555777");
    expect(res.ghStatus).toBe(200);
  });
});
