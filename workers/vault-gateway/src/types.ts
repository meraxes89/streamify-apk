export interface Env {
  SUPABASE_URL: string;
  SUPABASE_JWKS_URL: string;
  SUPABASE_SERVICE_ROLE_KEY: string;
  /** JSON array of ShardCredential or fallback single token via GH_VAULT_PAT */
  GH_STORAGE_CONFIG_JSON?: string;
  GH_VAULT_PAT?: string;
  ACTIVE_SHARD_KEYS: string;
  RELEASE_ASSET_SOFT_CAP?: string;
  VAULT_READ_ONLY?: string;
  SLOT_COORDINATOR?: DurableObjectNamespace;
}

export interface ShardCredential {
  shard_key: string; // e.g. "sireendrive1/streamify-vault-shard-01"
  token: string;
}

export interface AuthUser {
  sub: string;
  email?: string;
  role?: string;
}

export interface WritableReleaseRow {
  release_pk: number | null;
  remote_release_id: string | null;
  tag_name: string | null;
  asset_count: number;
  needs_new_tag: string | null;
}

export interface VaultFileAccessRow {
  file_id: string;
  user_id: string;
  version: number;
  state: string;
  thumb_release_pk: number | null;
  thumb_asset_id: string | null;
  thumb_pack_offset: number | null;
  thumb_stored_size: number | null;
}

export interface VaultChunkAccessRow {
  chunk_index: number;
  release_pk: number;
  remote_asset_id: string;
  pack_offset: number;
  plain_size: number;
  stored_size: number;
  storage_releases: {
    driver: string;
    shard_key: string;
  };
}

export interface PackManifestItem {
  kind?: "FILE" | "THUMB";
  file_id?: string;
  folder_id?: string | null;
  name?: string;
  size_bytes?: number;
  mime_type?: string;
  media_category?: "VIDEO" | "AUDIO" | "IMAGE" | "DOCUMENT" | "ARCHIVE" | "OTHER";
  wrapped_dek_b64?: string;
  blake3_hex?: string;
  chunk_blake3_hex?: string;
  media_meta_json?: Record<string, unknown> | null;
  pack_offset: number;
  stored_size: number;
  thumb_pack_offset?: number;
  thumb_stored_size?: number;
}

export interface SignRequestBody {
  file_id?: string;
  version?: number;
  chunk_indices?: number[];
  include_thumb?: boolean;
  thumb_file_ids?: string[];
}

export interface SignedUrlEntry {
  url: string;
  pack_offset: number;
  stored_size: number;
  expires_at: number; // unix epoch seconds
  cache_hit: boolean;
}

export interface StorageDriver {
  readonly driverId: "gh_release";
  ensurePrivateShard(shard: ShardCredential): Promise<void>;
  ensureRelease(shard: ShardCredential, tagName: string): Promise<{ releaseId: string; tagName: string }>;
  uploadAssetZeroCopy(
    shard: ShardCredential,
    releaseId: string,
    assetName: string,
    contentLength: number,
    body: ReadableStream<Uint8Array>,
  ): Promise<{ assetId: string; ghStatus: number; rateRemaining: string | null }>;
  resolveSignedAssetUrl(
    shard: ShardCredential,
    userHash: string,
    remoteAssetId: string,
    nowSec?: number,
  ): Promise<{ url: string; expiresAt: number; cacheHit: boolean; ghStatus: number; rateRemaining: string | null }>;
}
