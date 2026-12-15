import type {
  Env,
  PackManifestItem,
  VaultChunkAccessRow,
  VaultFileAccessRow,
  WritableReleaseRow,
} from "../types";

export class SupabaseRpcError extends Error {
  constructor(
    public readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

export class SupabaseGatewayClient {
  private readonly baseUrl: string;

  constructor(
    private readonly env: Env,
    private readonly fetcher: typeof fetch = (input, init) => fetch(input, init),
  ) {
    this.baseUrl = env.SUPABASE_URL.replace(/\/$/, "");
  }

  private serviceHeaders(extra?: Record<string, string>): Record<string, string> {
    return {
      apikey: this.env.SUPABASE_SERVICE_ROLE_KEY,
      Authorization: `Bearer ${this.env.SUPABASE_SERVICE_ROLE_KEY}`,
      "Content-Type": "application/json",
      ...extra,
    };
  }

  private async rpc<T>(fnName: string, body: Record<string, unknown>): Promise<T> {
    const res = await this.fetcher(`${this.baseUrl}/rest/v1/rpc/${fnName}`, {
      method: "POST",
      headers: this.serviceHeaders(),
      body: JSON.stringify(body),
    });
    if (!res.ok) {
      const errText = await res.text();
      throw new SupabaseRpcError(res.status, `RPC ${fnName} failed (${res.status}): ${errText}`);
    }
    const text = await res.text();
    return (text ? JSON.parse(text) : null) as T;
  }

  async getWritableRelease(shardKey: string): Promise<WritableReleaseRow> {
    const rows = await this.rpc<WritableReleaseRow[]>("get_writable_release", {
      p_shard_key: shardKey,
    });
    const first = Array.isArray(rows) ? rows[0] : (rows as unknown as WritableReleaseRow | null);
    if (!first) {
      throw new SupabaseRpcError(500, "get_writable_release returned empty result");
    }
    return first;
  }

  async registerStorageRelease(
    driver: string,
    shardKey: string,
    remoteReleaseId: string,
    tagName: string,
  ): Promise<number> {
    return this.rpc<number>("register_storage_release", {
      p_driver: driver,
      p_shard_key: shardKey,
      p_remote_release_id: remoteReleaseId,
      p_tag_name: tagName,
    });
  }

  async confirmChunkUpload(params: {
    userId: string;
    fileId: string;
    version: number;
    chunkIndex: number;
    releasePk: number;
    remoteAssetId: string;
    plainSize: number;
    storedSize: number;
    blake3Hex: string;
  }): Promise<void> {
    await this.rpc<null>("confirm_chunk_upload_v3", {
      p_user_id: params.userId,
      p_file_id: params.fileId,
      p_version: params.version,
      p_chunk_index: params.chunkIndex,
      p_release_pk: params.releasePk,
      p_remote_asset_id: params.remoteAssetId,
      p_plain_size: params.plainSize,
      p_stored_size: params.storedSize,
      p_blake3_hex: params.blake3Hex,
    });
  }

  async commitPackArena(params: {
    userId: string;
    releasePk: number;
    remoteAssetId: string;
    items: PackManifestItem[];
  }): Promise<Record<string, unknown>> {
    return this.rpc<Record<string, unknown>>("commit_pack_arena", {
      p_user_id: params.userId,
      p_release_pk: params.releasePk,
      p_remote_asset_id: params.remoteAssetId,
      p_items: params.items,
    });
  }

  async getFileForUser(fileId: string, userId: string): Promise<VaultFileAccessRow | null> {
    const url = new URL(`${this.baseUrl}/rest/v1/vault_files`);
    url.searchParams.set("file_id", `eq.${fileId}`);
    url.searchParams.set("user_id", `eq.${userId}`);
    url.searchParams.set(
      "select",
      "file_id,user_id,version,state,thumb_release_pk,thumb_asset_id,thumb_pack_offset,thumb_stored_size",
    );
    url.searchParams.set("limit", "1");

    const res = await this.fetcher(url.toString(), {
      headers: this.serviceHeaders(),
    });
    if (!res.ok) {
      throw new SupabaseRpcError(res.status, `Failed to query vault_files (${res.status})`);
    }
    const rows = (await res.json()) as VaultFileAccessRow[];
    return rows[0] ?? null;
  }

  async getThumbFilesForUser(fileIds: string[], userId: string): Promise<VaultFileAccessRow[]> {
    if (fileIds.length === 0) return [];
    const url = new URL(`${this.baseUrl}/rest/v1/vault_files`);
    url.searchParams.set("file_id", `in.(${fileIds.join(",")})`);
    url.searchParams.set("user_id", `eq.${userId}`);
    url.searchParams.set("state", "in.(ACTIVE,UPLOADING)");
    url.searchParams.set(
      "select",
      "file_id,user_id,version,state,thumb_release_pk,thumb_asset_id,thumb_pack_offset,thumb_stored_size",
    );

    const res = await this.fetcher(url.toString(), {
      headers: this.serviceHeaders(),
    });
    if (!res.ok) {
      throw new SupabaseRpcError(res.status, `Failed to query thumb vault_files (${res.status})`);
    }
    return (await res.json()) as VaultFileAccessRow[];
  }

  async getChunksForSigning(
    fileId: string,
    version: number,
    chunkIndices: number[],
  ): Promise<VaultChunkAccessRow[]> {
    if (chunkIndices.length === 0) return [];
    const url = new URL(`${this.baseUrl}/rest/v1/vault_chunks`);
    url.searchParams.set("file_id", `eq.${fileId}`);
    url.searchParams.set("version", `eq.${version}`);
    url.searchParams.set("chunk_index", `in.(${chunkIndices.join(",")})`);
    url.searchParams.set(
      "select",
      "chunk_index,release_pk,remote_asset_id,pack_offset,plain_size,stored_size,storage_releases(driver,shard_key)",
    );

    const res = await this.fetcher(url.toString(), {
      headers: this.serviceHeaders(),
    });
    if (!res.ok) {
      throw new SupabaseRpcError(res.status, `Failed to query vault_chunks (${res.status})`);
    }
    return (await res.json()) as VaultChunkAccessRow[];
  }

  async getReleaseShardByPk(releasePk: number): Promise<{ driver: string; shard_key: string } | null> {
    const url = new URL(`${this.baseUrl}/rest/v1/storage_releases`);
    url.searchParams.set("release_pk", `eq.${releasePk}`);
    url.searchParams.set("select", "driver,shard_key");
    url.searchParams.set("limit", "1");

    const res = await this.fetcher(url.toString(), {
      headers: this.serviceHeaders(),
    });
    if (!res.ok) {
      throw new SupabaseRpcError(res.status, `Failed to query storage_releases (${res.status})`);
    }
    const rows = (await res.json()) as Array<{ driver: string; shard_key: string }>;
    return rows[0] ?? null;
  }
}
