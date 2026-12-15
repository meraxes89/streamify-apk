-- ============================================================================
-- S28: Streamify Vault V3 (Zero-Knowledge Private Cloud Drive Metadata Schema)
-- ============================================================================
-- Pure-relational metadata & keyring only. Zero binary blobs live in Supabase;
-- all encrypted chunks and ~20 KB WebP thumbnails live in private GitHub
-- Release assets via Cloudflare Worker `vault-gateway`.
-- ============================================================================

-- ----------------------------------------------------------------------------
-- 1. PORTABLE MULTI-DEVICE ZERO-KNOWLEDGE KEYRING
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_vault_keys (
    user_id                UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    kdf_salt_b64           TEXT NOT NULL,
    kdf_params_json        JSONB NOT NULL, -- {"alg":"argon2id","m":65536,"t":3,"p":2}
    wrapped_umk_passphrase TEXT NOT NULL,  -- XChaCha20-Poly1305(KEK, UMK)
    wrapped_umk_recovery   TEXT NOT NULL,  -- XChaCha20-Poly1305(RecoveryKey, UMK)
    key_version            INTEGER NOT NULL DEFAULT 1,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE public.user_vault_keys ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_vault_keys FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS user_vault_keys_owner_all ON public.user_vault_keys;
CREATE POLICY user_vault_keys_owner_all
    ON public.user_vault_keys
    FOR ALL
    TO authenticated
    USING (user_id = auth.uid())
    WITH CHECK (user_id = auth.uid());

REVOKE ALL ON public.user_vault_keys FROM PUBLIC, anon;
GRANT SELECT, INSERT, UPDATE ON public.user_vault_keys TO authenticated;
GRANT ALL ON public.user_vault_keys TO service_role;

-- ----------------------------------------------------------------------------
-- 2. STORAGE SHARDS & AUTO-ROLLING RELEASES (Pluggable Driver Seam)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.storage_releases (
    release_pk        BIGSERIAL PRIMARY KEY,
    driver            TEXT NOT NULL DEFAULT 'gh_release', -- 'gh_release' | 'hf_lfs' | 'b2_s3'
    shard_key         TEXT NOT NULL,                      -- e.g. 'sireendrive1/streamify-vault-shard-01'
    remote_release_id TEXT NOT NULL,                      -- GitHub numeric release_id
    tag_name          TEXT NOT NULL,                      -- 'r-0001', 'r-0002', ...
    asset_count       INTEGER NOT NULL DEFAULT 0 CHECK (asset_count >= 0),
    is_writable       BOOLEAN NOT NULL DEFAULT TRUE,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    UNIQUE (shard_key, tag_name)
);

CREATE INDEX IF NOT EXISTS idx_storage_releases_writable
    ON public.storage_releases (shard_key, release_pk DESC)
    WHERE is_writable = TRUE;

ALTER TABLE public.storage_releases ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.storage_releases FORCE ROW LEVEL SECURITY;
REVOKE ALL ON public.storage_releases FROM PUBLIC, anon, authenticated;
GRANT ALL ON public.storage_releases TO service_role;

-- ----------------------------------------------------------------------------
-- 3. USER QUOTA & SYNC WATERMARK
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_quotas (
    user_id         UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
    used_bytes      BIGINT NOT NULL DEFAULT 0 CHECK (used_bytes >= 0),
    in_flight_bytes BIGINT NOT NULL DEFAULT 0 CHECK (in_flight_bytes >= 0),
    trash_bytes     BIGINT NOT NULL DEFAULT 0 CHECK (trash_bytes >= 0),
    quota_bytes     BIGINT NOT NULL DEFAULT 107374182400 CHECK (quota_bytes >= 0), -- 100 GiB default
    file_count      INTEGER NOT NULL DEFAULT 0 CHECK (file_count >= 0),
    last_sync_seq   BIGINT NOT NULL DEFAULT 0 CHECK (last_sync_seq >= 0),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE public.user_quotas ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_quotas FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS user_quotas_owner_select ON public.user_quotas;
CREATE POLICY user_quotas_owner_select
    ON public.user_quotas
    FOR SELECT
    TO authenticated
    USING (user_id = auth.uid());

REVOKE ALL ON public.user_quotas FROM PUBLIC, anon;
GRANT SELECT ON public.user_quotas TO authenticated;
GRANT ALL ON public.user_quotas TO service_role;

-- ----------------------------------------------------------------------------
-- 4. VIRTUAL FOLDERS (NULLS NOT DISTINCT Root Protection)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.vault_folders (
    folder_id     UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id       UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    parent_id     UUID REFERENCES public.vault_folders(folder_id) ON DELETE CASCADE,
    name          TEXT NOT NULL CHECK (char_length(name) BETWEEN 1 AND 255),
    color_hex     TEXT,
    is_starred    BOOLEAN NOT NULL DEFAULT FALSE,
    state         TEXT NOT NULL DEFAULT 'ACTIVE' CHECK (state IN ('ACTIVE', 'TRASHED', 'DELETED')),
    trash_root_id UUID,
    trashed_at    TIMESTAMPTZ,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_vault_folders_unique_active
    ON public.vault_folders (user_id, parent_id, name)
    NULLS NOT DISTINCT
    WHERE state = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_vault_folders_user_parent
    ON public.vault_folders (user_id, parent_id)
    WHERE state = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_vault_folders_trash_root
    ON public.vault_folders (user_id, trash_root_id)
    WHERE state = 'TRASHED';

ALTER TABLE public.vault_folders ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.vault_folders FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS vault_folders_owner_select ON public.vault_folders;
CREATE POLICY vault_folders_owner_select
    ON public.vault_folders
    FOR SELECT
    TO authenticated
    USING (user_id = auth.uid());

REVOKE ALL ON public.vault_folders FROM PUBLIC, anon;
GRANT SELECT ON public.vault_folders TO authenticated;
GRANT ALL ON public.vault_folders TO service_role;

-- ----------------------------------------------------------------------------
-- 5. LOGICAL FILES (With Thumbnail Packfile Pointers & 48h Upload Lease)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.vault_files (
    file_id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id           UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    folder_id         UUID REFERENCES public.vault_folders(folder_id) ON DELETE SET NULL,
    name              TEXT NOT NULL CHECK (char_length(name) BETWEEN 1 AND 255),
    version           INTEGER NOT NULL DEFAULT 1,
    size_bytes        BIGINT NOT NULL CHECK (size_bytes >= 0),
    mime_type         TEXT NOT NULL,
    media_category    TEXT NOT NULL CHECK (media_category IN ('VIDEO', 'AUDIO', 'IMAGE', 'DOCUMENT', 'ARCHIVE', 'OTHER')),
    crypto_version    INTEGER NOT NULL DEFAULT 1,
    chunk_size        INTEGER NOT NULL DEFAULT 67108864,  -- 64 MiB
    chunk_count       INTEGER NOT NULL CHECK (chunk_count >= 0),
    frame_size        INTEGER NOT NULL DEFAULT 1048576,   -- 1 MiB sequential sub-frame
    wrapped_dek_b64   TEXT NOT NULL,
    thumb_release_pk  BIGINT REFERENCES public.storage_releases(release_pk),
    thumb_asset_id    TEXT,
    thumb_pack_offset BIGINT CHECK (thumb_pack_offset IS NULL OR thumb_pack_offset >= 0),
    thumb_stored_size INTEGER CHECK (thumb_stored_size IS NULL OR thumb_stored_size >= 0),
    media_meta_json   JSONB,
    blake3_hex        TEXT NOT NULL,
    is_starred        BOOLEAN NOT NULL DEFAULT FALSE,
    last_opened_at    TIMESTAMPTZ,
    state             TEXT NOT NULL DEFAULT 'UPLOADING' CHECK (state IN ('UPLOADING', 'ACTIVE', 'TRASHED', 'DELETED')),
    trash_root_id     UUID,
    trashed_at        TIMESTAMPTZ,
    upload_expires_at TIMESTAMPTZ,
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_vault_files_unique_active
    ON public.vault_files (user_id, folder_id, name)
    NULLS NOT DISTINCT
    WHERE state IN ('UPLOADING', 'ACTIVE');

CREATE INDEX IF NOT EXISTS idx_vault_files_user_folder
    ON public.vault_files (user_id, folder_id)
    WHERE state = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_vault_files_user_recent
    ON public.vault_files (user_id, last_opened_at DESC)
    WHERE state = 'ACTIVE';

CREATE INDEX IF NOT EXISTS idx_vault_files_user_trash
    ON public.vault_files (user_id, trashed_at DESC)
    WHERE state = 'TRASHED';

CREATE INDEX IF NOT EXISTS idx_vault_files_uploading_expiry
    ON public.vault_files (upload_expires_at)
    WHERE state = 'UPLOADING';

ALTER TABLE public.vault_files ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.vault_files FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS vault_files_owner_select ON public.vault_files;
CREATE POLICY vault_files_owner_select
    ON public.vault_files
    FOR SELECT
    TO authenticated
    USING (user_id = auth.uid());

REVOKE ALL ON public.vault_files FROM PUBLIC, anon;
GRANT SELECT ON public.vault_files TO authenticated;
GRANT ALL ON public.vault_files TO service_role;

-- ----------------------------------------------------------------------------
-- 6. IMMUTABLE CHUNK MAP (64 MiB Chunks & Packfile Arena Offsets)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.vault_chunks (
    file_id         UUID NOT NULL REFERENCES public.vault_files(file_id) ON DELETE CASCADE,
    version         INTEGER NOT NULL,
    chunk_index     INTEGER NOT NULL CHECK (chunk_index >= 0),
    release_pk      BIGINT NOT NULL REFERENCES public.storage_releases(release_pk),
    remote_asset_id TEXT NOT NULL,
    pack_offset     BIGINT NOT NULL DEFAULT 0 CHECK (pack_offset >= 0),
    plain_size      INTEGER NOT NULL CHECK (plain_size >= 0),
    stored_size     INTEGER NOT NULL CHECK (stored_size >= 0),
    blake3_hex      TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (file_id, version, chunk_index)
);

CREATE INDEX IF NOT EXISTS idx_vault_chunks_asset
    ON public.vault_chunks (remote_asset_id);

ALTER TABLE public.vault_chunks ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.vault_chunks FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS vault_chunks_owner_select ON public.vault_chunks;
CREATE POLICY vault_chunks_owner_select
    ON public.vault_chunks
    FOR SELECT
    TO authenticated
    USING (
        EXISTS (
            SELECT 1 FROM public.vault_files f
            WHERE f.file_id = vault_chunks.file_id
              AND f.user_id = auth.uid()
        )
    );

REVOKE ALL ON public.vault_chunks FROM PUBLIC, anon;
GRANT SELECT ON public.vault_chunks TO authenticated;
GRANT ALL ON public.vault_chunks TO service_role;

-- ----------------------------------------------------------------------------
-- 7. PER-USER DELTA SYNC LOG (Race-Free Monotonic seq)
-- ----------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.vault_sync_log (
    user_id       UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    seq           BIGINT NOT NULL,
    entity_type   TEXT NOT NULL CHECK (entity_type IN ('FOLDER', 'FILE', 'QUOTA')),
    op            TEXT NOT NULL CHECK (op IN ('UPSERT', 'DELETE')),
    entity_id     UUID NOT NULL,
    snapshot_json JSONB,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, seq)
);

ALTER TABLE public.vault_sync_log ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.vault_sync_log FORCE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS vault_sync_log_owner_select ON public.vault_sync_log;
CREATE POLICY vault_sync_log_owner_select
    ON public.vault_sync_log
    FOR SELECT
    TO authenticated
    USING (user_id = auth.uid());

REVOKE ALL ON public.vault_sync_log FROM PUBLIC, anon;
GRANT SELECT ON public.vault_sync_log TO authenticated;
GRANT ALL ON public.vault_sync_log TO service_role;

-- ============================================================================
-- 8. INTERNAL VALIDATION & ATOMIC RPCS
-- ============================================================================

CREATE OR REPLACE FUNCTION public.validate_vault_name(p_name TEXT)
RETURNS TEXT
LANGUAGE plpgsql
IMMUTABLE
SET search_path = public, pg_temp
AS $$
DECLARE
    v_clean TEXT;
BEGIN
    IF p_name IS NULL THEN
        RAISE EXCEPTION 'Name cannot be null' USING ERRCODE = '22023';
    END IF;
    v_clean := btrim(p_name);
    IF char_length(v_clean) = 0 OR char_length(v_clean) > 255 THEN
        RAISE EXCEPTION 'Name length must be between 1 and 255 characters' USING ERRCODE = '22023';
    END IF;
    IF v_clean ~ '[/\\]' OR v_clean ~ '[[:cntrl:]]' OR v_clean = '.' OR v_clean = '..' THEN
        RAISE EXCEPTION 'Name contains forbidden path characters' USING ERRCODE = '22023';
    END IF;
    RETURN v_clean;
END;
$$;

-- Ensure user_quotas row exists for caller
CREATE OR REPLACE FUNCTION public.ensure_user_quota(p_user_id UUID DEFAULT auth.uid())
RETURNS public.user_quotas
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid UUID := COALESCE(p_user_id, auth.uid());
    v_row public.user_quotas;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;
    IF auth.uid() IS NOT NULL AND v_uid <> auth.uid() THEN
        RAISE EXCEPTION 'Cross-tenant quota initialization forbidden' USING ERRCODE = '42501';
    END IF;

    INSERT INTO public.user_quotas (user_id)
    VALUES (v_uid)
    ON CONFLICT (user_id) DO NOTHING;

    SELECT * INTO v_row FROM public.user_quotas WHERE user_id = v_uid;
    RETURN v_row;
END;
$$;

REVOKE ALL ON FUNCTION public.ensure_user_quota(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.ensure_user_quota(UUID) TO authenticated, service_role;

-- Internal race-free sync log append (locks user_quotas row via FOR UPDATE)
CREATE OR REPLACE FUNCTION public.append_sync_event(
    p_user_id     UUID,
    p_entity_type TEXT,
    p_op          TEXT,
    p_entity_id   UUID,
    p_snapshot    JSONB
)
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_next_seq BIGINT;
BEGIN
    INSERT INTO public.user_quotas (user_id) VALUES (p_user_id) ON CONFLICT (user_id) DO NOTHING;

    UPDATE public.user_quotas
    SET last_sync_seq = last_sync_seq + 1,
        updated_at = NOW()
    WHERE user_id = p_user_id
    RETURNING last_sync_seq INTO v_next_seq;

    INSERT INTO public.vault_sync_log (user_id, seq, entity_type, op, entity_id, snapshot_json)
    VALUES (p_user_id, v_next_seq, p_entity_type, p_op, p_entity_id, p_snapshot);

    RETURN v_next_seq;
END;
$$;

REVOKE ALL ON FUNCTION public.append_sync_event(UUID, TEXT, TEXT, UUID, JSONB) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.append_sync_event(UUID, TEXT, TEXT, UUID, JSONB) TO service_role;

-- ----------------------------------------------------------------------------
-- Two-Phase Release Slot Allocation (Gateway-Only)
-- Phase A: read writable release or mint next tag under advisory lock (NO +1 yet)
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.get_writable_release(p_shard_key TEXT)
RETURNS TABLE(
    release_pk        BIGINT,
    remote_release_id TEXT,
    tag_name          TEXT,
    asset_count       INTEGER,
    needs_new_tag     TEXT
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_rec      RECORD;
    v_next_num INTEGER;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('release_rollover:' || p_shard_key));

    SELECT s.* INTO v_rec
    FROM public.storage_releases s
    WHERE s.shard_key = p_shard_key AND s.is_writable = TRUE
    ORDER BY s.release_pk DESC
    LIMIT 1;

    IF FOUND AND v_rec.asset_count < 940 THEN
        RETURN QUERY SELECT v_rec.release_pk, v_rec.remote_release_id, v_rec.tag_name, v_rec.asset_count, NULL::TEXT;
        RETURN;
    END IF;

    IF FOUND THEN
        UPDATE public.storage_releases
        SET is_writable = FALSE
        WHERE storage_releases.release_pk = v_rec.release_pk;
    END IF;

    SELECT COALESCE(MAX(substring(s.tag_name FROM 3)::INTEGER), 0) + 1
    INTO v_next_num
    FROM public.storage_releases s
    WHERE s.shard_key = p_shard_key AND s.tag_name ~ '^r-[0-9]+$';

    RETURN QUERY SELECT NULL::BIGINT, NULL::TEXT, NULL::TEXT, 0, ('r-' || lpad(v_next_num::TEXT, 4, '0'));
END;
$$;

REVOKE ALL ON FUNCTION public.get_writable_release(TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.get_writable_release(TEXT) TO service_role;

-- Idempotent registration of a newly created GitHub release
CREATE OR REPLACE FUNCTION public.register_storage_release(
    p_driver            TEXT,
    p_shard_key         TEXT,
    p_remote_release_id TEXT,
    p_tag_name          TEXT
)
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_pk BIGINT;
BEGIN
    PERFORM pg_advisory_xact_lock(hashtext('release_rollover:' || p_shard_key));

    INSERT INTO public.storage_releases (driver, shard_key, remote_release_id, tag_name, asset_count, is_writable)
    VALUES (COALESCE(p_driver, 'gh_release'), p_shard_key, p_remote_release_id, p_tag_name, 0, TRUE)
    ON CONFLICT (shard_key, tag_name) DO UPDATE
        SET remote_release_id = EXCLUDED.remote_release_id
    RETURNING release_pk INTO v_pk;

    RETURN v_pk;
END;
$$;

REVOKE ALL ON FUNCTION public.register_storage_release(TEXT, TEXT, TEXT, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.register_storage_release(TEXT, TEXT, TEXT, TEXT) TO service_role;

-- ----------------------------------------------------------------------------
-- Large File Upload Reservation, Two-Phase Chunk Confirm, and Atomic Commit
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.reserve_vault_upload(
    p_folder_id      UUID,
    p_name           TEXT,
    p_size_bytes     BIGINT,
    p_mime_type      TEXT,
    p_media_category TEXT,
    p_chunk_size     INTEGER,
    p_chunk_count    INTEGER,
    p_frame_size     INTEGER,
    p_wrapped_dek    TEXT,
    p_blake3_hex     TEXT,
    p_media_meta     JSONB DEFAULT NULL
)
RETURNS TABLE(file_id UUID, version INTEGER, upload_expires_at TIMESTAMPTZ)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_clean_name TEXT := public.validate_vault_name(p_name);
    v_quota      public.user_quotas;
    v_file_id    UUID;
    v_ver        INTEGER;
    v_exp        TIMESTAMPTZ := NOW() + INTERVAL '48 hours';
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;
    IF p_size_bytes < 0 OR p_chunk_count < 1 THEN
        RAISE EXCEPTION 'Invalid size or chunk_count' USING ERRCODE = '22023';
    END IF;

    IF p_folder_id IS NOT NULL THEN
        PERFORM 1 FROM public.vault_folders f
        WHERE f.folder_id = p_folder_id AND f.user_id = v_uid AND f.state = 'ACTIVE';
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Target folder not found or inactive' USING ERRCODE = '23503';
        END IF;
    END IF;

    INSERT INTO public.user_quotas (user_id) VALUES (v_uid) ON CONFLICT (user_id) DO NOTHING;

    SELECT * INTO v_quota FROM public.user_quotas WHERE user_id = v_uid FOR UPDATE;
    IF (v_quota.used_bytes + v_quota.in_flight_bytes + p_size_bytes) > v_quota.quota_bytes THEN
        RAISE EXCEPTION 'Storage quota exceeded' USING ERRCODE = '53100';
    END IF;

    INSERT INTO public.vault_files (
        user_id, folder_id, name, version, size_bytes, mime_type, media_category,
        crypto_version, chunk_size, chunk_count, frame_size, wrapped_dek_b64,
        media_meta_json, blake3_hex, state, upload_expires_at
    ) VALUES (
        v_uid, p_folder_id, v_clean_name, 1, p_size_bytes, p_mime_type, p_media_category,
        1, p_chunk_size, p_chunk_count, p_frame_size, p_wrapped_dek,
        p_media_meta, p_blake3_hex, 'UPLOADING', v_exp
    )
    RETURNING vault_files.file_id, vault_files.version INTO v_file_id, v_ver;

    UPDATE public.user_quotas
    SET in_flight_bytes = in_flight_bytes + p_size_bytes,
        updated_at = NOW()
    WHERE user_id = v_uid;

    RETURN QUERY SELECT v_file_id, v_ver, v_exp;
END;
$$;

REVOKE ALL ON FUNCTION public.reserve_vault_upload(UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.reserve_vault_upload(UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB) TO authenticated;

-- Phase B: Post-201 chunk confirmation (called ONLY by vault-gateway service_role)
CREATE OR REPLACE FUNCTION public.confirm_chunk_upload_v3(
    p_user_id         UUID,
    p_file_id         UUID,
    p_version         INTEGER,
    p_chunk_index     INTEGER,
    p_release_pk      BIGINT,
    p_remote_asset_id TEXT,
    p_plain_size      INTEGER,
    p_stored_size     INTEGER,
    p_blake3_hex      TEXT
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_new_count INTEGER;
BEGIN
    UPDATE public.vault_files
    SET upload_expires_at = NOW() + INTERVAL '48 hours',
        updated_at = NOW()
    WHERE file_id = p_file_id
      AND user_id = p_user_id
      AND version = p_version
      AND state = 'UPLOADING';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Active UPLOADING file reservation not found' USING ERRCODE = 'P0002';
    END IF;

    INSERT INTO public.vault_chunks (
        file_id, version, chunk_index, release_pk, remote_asset_id,
        pack_offset, plain_size, stored_size, blake3_hex
    ) VALUES (
        p_file_id, p_version, p_chunk_index, p_release_pk, p_remote_asset_id,
        0, p_plain_size, p_stored_size, p_blake3_hex
    )
    ON CONFLICT (file_id, version, chunk_index) DO UPDATE
        SET release_pk = EXCLUDED.release_pk,
            remote_asset_id = EXCLUDED.remote_asset_id,
            plain_size = EXCLUDED.plain_size,
            stored_size = EXCLUDED.stored_size,
            blake3_hex = EXCLUDED.blake3_hex;

    UPDATE public.storage_releases
    SET asset_count = asset_count + 1,
        is_writable = CASE WHEN asset_count + 1 >= 940 THEN FALSE ELSE is_writable END
    WHERE release_pk = p_release_pk
    RETURNING asset_count INTO v_new_count;
END;
$$;

REVOKE ALL ON FUNCTION public.confirm_chunk_upload_v3(UUID, UUID, INTEGER, INTEGER, BIGINT, TEXT, INTEGER, INTEGER, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.confirm_chunk_upload_v3(UUID, UUID, INTEGER, INTEGER, BIGINT, TEXT, INTEGER, INTEGER, TEXT) TO service_role;

-- Atomic commit after all 0..chunk_count-1 chunks exist
CREATE OR REPLACE FUNCTION public.commit_vault_file(
    p_file_id           UUID,
    p_thumb_release_pk  BIGINT DEFAULT NULL,
    p_thumb_asset_id    TEXT DEFAULT NULL,
    p_thumb_pack_offset BIGINT DEFAULT NULL,
    p_thumb_stored_size INTEGER DEFAULT NULL
)
RETURNS public.vault_files
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_file        public.vault_files;
    v_chunk_count INTEGER;
    v_now         TIMESTAMPTZ := NOW();
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    SELECT * INTO v_file
    FROM public.vault_files
    WHERE file_id = p_file_id AND user_id = v_uid
    FOR UPDATE;

    IF NOT FOUND OR v_file.state <> 'UPLOADING' THEN
        RAISE EXCEPTION 'File not found in UPLOADING state' USING ERRCODE = 'P0002';
    END IF;

    SELECT COUNT(*) INTO v_chunk_count
    FROM public.vault_chunks
    WHERE file_id = v_file.file_id AND version = v_file.version;

    IF v_chunk_count <> v_file.chunk_count THEN
        RAISE EXCEPTION 'Expected % chunks, found %', v_file.chunk_count, v_chunk_count USING ERRCODE = '22023';
    END IF;

    UPDATE public.user_quotas
    SET in_flight_bytes = GREATEST(0, in_flight_bytes - v_file.size_bytes),
        used_bytes = used_bytes + v_file.size_bytes,
        file_count = file_count + 1,
        updated_at = v_now
    WHERE user_id = v_uid;

    UPDATE public.vault_files
    SET state = 'ACTIVE',
        upload_expires_at = NULL,
        thumb_release_pk = COALESCE(p_thumb_release_pk, thumb_release_pk),
        thumb_asset_id = COALESCE(p_thumb_asset_id, thumb_asset_id),
        thumb_pack_offset = COALESCE(p_thumb_pack_offset, thumb_pack_offset),
        thumb_stored_size = COALESCE(p_thumb_stored_size, thumb_stored_size),
        updated_at = v_now
    WHERE file_id = v_file.file_id
    RETURNING * INTO v_file;

    PERFORM public.append_sync_event(
        v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file)
    );

    RETURN v_file;
END;
$$;

REVOKE ALL ON FUNCTION public.commit_vault_file(UUID, BIGINT, TEXT, BIGINT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.commit_vault_file(UUID, BIGINT, TEXT, BIGINT, INTEGER) TO authenticated;

-- ----------------------------------------------------------------------------
-- Packfile Arena Atomic Commit (<4 MiB Files & Encrypted Thumbnails)
-- Called ONLY by vault-gateway service_role after GitHub 201 Created.
-- p_items JSONB array elements:
--   kind: 'FILE' | 'THUMB'
--   file_id, folder_id, name, size_bytes, mime_type, media_category,
--   wrapped_dek_b64, blake3_hex, media_meta_json,
--   pack_offset, stored_size, chunk_blake3_hex,
--   thumb_pack_offset, thumb_stored_size (optional inline thumb for same pack)
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.commit_pack_arena(
    p_user_id         UUID,
    p_release_pk      BIGINT,
    p_remote_asset_id TEXT,
    p_items           JSONB
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_quota       public.user_quotas;
    v_item        JSONB;
    v_total_bytes BIGINT := 0;
    v_file_count  INTEGER := 0;
    v_file        public.vault_files;
    v_file_id     UUID;
    v_clean_name  TEXT;
    v_now         TIMESTAMPTZ := NOW();
    v_committed   JSONB := '[]'::jsonb;
BEGIN
    IF p_items IS NULL OR jsonb_typeof(p_items) <> 'array' OR jsonb_array_length(p_items) = 0 THEN
        RAISE EXCEPTION 'Pack manifest must be a non-empty array' USING ERRCODE = '22023';
    END IF;

    INSERT INTO public.user_quotas (user_id) VALUES (p_user_id) ON CONFLICT (user_id) DO NOTHING;
    SELECT * INTO v_quota FROM public.user_quotas WHERE user_id = p_user_id FOR UPDATE;

    -- Pre-sum FILE sizes to enforce quota atomically
    FOR v_item IN SELECT * FROM jsonb_array_elements(p_items) LOOP
        IF COALESCE(v_item->>'kind', 'FILE') = 'FILE' THEN
            v_total_bytes := v_total_bytes + (v_item->>'size_bytes')::BIGINT;
            v_file_count := v_file_count + 1;
        END IF;
    END LOOP;

    IF (v_quota.used_bytes + v_quota.in_flight_bytes + v_total_bytes) > v_quota.quota_bytes THEN
        RAISE EXCEPTION 'Storage quota exceeded for packfile' USING ERRCODE = '53100';
    END IF;

    -- +1 asset_count for the entire pack asset
    UPDATE public.storage_releases
    SET asset_count = asset_count + 1,
        is_writable = CASE WHEN asset_count + 1 >= 940 THEN FALSE ELSE is_writable END
    WHERE release_pk = p_release_pk;

    FOR v_item IN SELECT * FROM jsonb_array_elements(p_items) LOOP
        IF COALESCE(v_item->>'kind', 'FILE') = 'THUMB' THEN
            UPDATE public.vault_files
            SET thumb_release_pk = p_release_pk,
                thumb_asset_id = p_remote_asset_id,
                thumb_pack_offset = (v_item->>'pack_offset')::BIGINT,
                thumb_stored_size = (v_item->>'stored_size')::INTEGER,
                updated_at = v_now
            WHERE file_id = (v_item->>'file_id')::UUID
              AND user_id = p_user_id
            RETURNING * INTO v_file;

            IF FOUND AND v_file.state = 'ACTIVE' THEN
                PERFORM public.append_sync_event(p_user_id, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
            END IF;
        ELSE
            v_file_id := COALESCE((v_item->>'file_id')::UUID, gen_random_uuid());
            v_clean_name := public.validate_vault_name(v_item->>'name');

            INSERT INTO public.vault_files (
                file_id, user_id, folder_id, name, version, size_bytes, mime_type,
                media_category, crypto_version, chunk_size, chunk_count, frame_size,
                wrapped_dek_b64, thumb_release_pk, thumb_asset_id,
                thumb_pack_offset, thumb_stored_size, media_meta_json, blake3_hex, state,
                created_at, updated_at
            ) VALUES (
                v_file_id,
                p_user_id,
                NULLIF(v_item->>'folder_id', '')::UUID,
                v_clean_name,
                1,
                (v_item->>'size_bytes')::BIGINT,
                v_item->>'mime_type',
                v_item->>'media_category',
                1,
                67108864,
                1,
                1048576,
                v_item->>'wrapped_dek_b64',
                CASE WHEN v_item ? 'thumb_pack_offset' THEN p_release_pk ELSE NULL END,
                CASE WHEN v_item ? 'thumb_pack_offset' THEN p_remote_asset_id ELSE NULL END,
                (v_item->>'thumb_pack_offset')::BIGINT,
                (v_item->>'thumb_stored_size')::INTEGER,
                v_item->'media_meta_json',
                v_item->>'blake3_hex',
                'ACTIVE',
                v_now,
                v_now
            )
            RETURNING * INTO v_file;

            INSERT INTO public.vault_chunks (
                file_id, version, chunk_index, release_pk, remote_asset_id,
                pack_offset, plain_size, stored_size, blake3_hex
            ) VALUES (
                v_file.file_id,
                1,
                0,
                p_release_pk,
                p_remote_asset_id,
                (v_item->>'pack_offset')::BIGINT,
                (v_item->>'size_bytes')::INTEGER,
                (v_item->>'stored_size')::INTEGER,
                COALESCE(v_item->>'chunk_blake3_hex', v_item->>'blake3_hex')
            );

            PERFORM public.append_sync_event(p_user_id, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
            v_committed := v_committed || jsonb_build_array(v_file.file_id);
        END IF;
    END LOOP;

    IF v_total_bytes > 0 OR v_file_count > 0 THEN
        UPDATE public.user_quotas
        SET used_bytes = used_bytes + v_total_bytes,
            file_count = file_count + v_file_count,
            updated_at = v_now
        WHERE user_id = p_user_id;
    END IF;

    RETURN jsonb_build_object(
        'remote_asset_id', p_remote_asset_id,
        'committed_file_ids', v_committed,
        'added_bytes', v_total_bytes,
        'added_files', v_file_count
    );
END;
$$;

REVOKE ALL ON FUNCTION public.commit_pack_arena(UUID, BIGINT, TEXT, JSONB) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.commit_pack_arena(UUID, BIGINT, TEXT, JSONB) TO service_role;

-- ----------------------------------------------------------------------------
-- Folder & File Catalog Mutations (All Emit Sync Events)
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.create_vault_folder(
    p_parent_id UUID,
    p_name      TEXT,
    p_color_hex TEXT DEFAULT NULL
)
RETURNS public.vault_folders
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_clean_name TEXT := public.validate_vault_name(p_name);
    v_folder     public.vault_folders;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    IF p_parent_id IS NOT NULL THEN
        PERFORM 1 FROM public.vault_folders
        WHERE folder_id = p_parent_id AND user_id = v_uid AND state = 'ACTIVE';
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Parent folder not found' USING ERRCODE = '23503';
        END IF;
    END IF;

    INSERT INTO public.vault_folders (user_id, parent_id, name, color_hex)
    VALUES (v_uid, p_parent_id, v_clean_name, p_color_hex)
    RETURNING * INTO v_folder;

    PERFORM public.append_sync_event(v_uid, 'FOLDER', 'UPSERT', v_folder.folder_id, to_jsonb(v_folder));
    RETURN v_folder;
END;
$$;

REVOKE ALL ON FUNCTION public.create_vault_folder(UUID, TEXT, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_vault_folder(UUID, TEXT, TEXT) TO authenticated;

CREATE OR REPLACE FUNCTION public.rename_vault_item(
    p_id        UUID,
    p_is_folder BOOLEAN,
    p_new_name  TEXT
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_clean_name TEXT := public.validate_vault_name(p_new_name);
    v_folder     public.vault_folders;
    v_file       public.vault_files;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    IF p_is_folder THEN
        UPDATE public.vault_folders
        SET name = v_clean_name, updated_at = NOW()
        WHERE folder_id = p_id AND user_id = v_uid AND state = 'ACTIVE'
        RETURNING * INTO v_folder;
        IF NOT FOUND THEN RAISE EXCEPTION 'Folder not found' USING ERRCODE = 'P0002'; END IF;
        PERFORM public.append_sync_event(v_uid, 'FOLDER', 'UPSERT', v_folder.folder_id, to_jsonb(v_folder));
    ELSE
        UPDATE public.vault_files
        SET name = v_clean_name, updated_at = NOW()
        WHERE file_id = p_id AND user_id = v_uid AND state = 'ACTIVE'
        RETURNING * INTO v_file;
        IF NOT FOUND THEN RAISE EXCEPTION 'File not found' USING ERRCODE = 'P0002'; END IF;
        PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.rename_vault_item(UUID, BOOLEAN, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.rename_vault_item(UUID, BOOLEAN, TEXT) TO authenticated;

CREATE OR REPLACE FUNCTION public.set_vault_starred(
    p_id        UUID,
    p_is_folder BOOLEAN,
    p_starred   BOOLEAN
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid    UUID := auth.uid();
    v_folder public.vault_folders;
    v_file   public.vault_files;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    IF p_is_folder THEN
        UPDATE public.vault_folders
        SET is_starred = p_starred, updated_at = NOW()
        WHERE folder_id = p_id AND user_id = v_uid AND state = 'ACTIVE'
        RETURNING * INTO v_folder;
        IF NOT FOUND THEN RAISE EXCEPTION 'Folder not found' USING ERRCODE = 'P0002'; END IF;
        PERFORM public.append_sync_event(v_uid, 'FOLDER', 'UPSERT', v_folder.folder_id, to_jsonb(v_folder));
    ELSE
        UPDATE public.vault_files
        SET is_starred = p_starred, updated_at = NOW()
        WHERE file_id = p_id AND user_id = v_uid AND state = 'ACTIVE'
        RETURNING * INTO v_file;
        IF NOT FOUND THEN RAISE EXCEPTION 'File not found' USING ERRCODE = 'P0002'; END IF;
        PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.set_vault_starred(UUID, BOOLEAN, BOOLEAN) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.set_vault_starred(UUID, BOOLEAN, BOOLEAN) TO authenticated;

CREATE OR REPLACE FUNCTION public.move_vault_items(
    p_folder_ids       UUID[],
    p_file_ids         UUID[],
    p_target_folder_id UUID
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid    UUID := auth.uid();
    v_fid    UUID;
    v_folder public.vault_folders;
    v_file   public.vault_files;
    v_cycle  BOOLEAN;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    IF p_target_folder_id IS NOT NULL THEN
        PERFORM 1 FROM public.vault_folders
        WHERE folder_id = p_target_folder_id AND user_id = v_uid AND state = 'ACTIVE';
        IF NOT FOUND THEN
            RAISE EXCEPTION 'Target folder not found' USING ERRCODE = '23503';
        END IF;
    END IF;

    IF p_folder_ids IS NOT NULL THEN
        FOREACH v_fid IN ARRAY p_folder_ids LOOP
            IF p_target_folder_id IS NOT NULL THEN
                WITH RECURSIVE ancestors AS (
                    SELECT folder_id, parent_id FROM public.vault_folders WHERE folder_id = p_target_folder_id AND user_id = v_uid
                    UNION ALL
                    SELECT f.folder_id, f.parent_id FROM public.vault_folders f JOIN ancestors a ON f.folder_id = a.parent_id
                )
                SELECT EXISTS(SELECT 1 FROM ancestors WHERE folder_id = v_fid) INTO v_cycle;
                IF v_cycle THEN
                    RAISE EXCEPTION 'Cannot move a folder into itself or its descendant' USING ERRCODE = '22023';
                END IF;
            END IF;

            UPDATE public.vault_folders
            SET parent_id = p_target_folder_id, updated_at = NOW()
            WHERE folder_id = v_fid AND user_id = v_uid AND state = 'ACTIVE'
            RETURNING * INTO v_folder;
            IF FOUND THEN
                PERFORM public.append_sync_event(v_uid, 'FOLDER', 'UPSERT', v_folder.folder_id, to_jsonb(v_folder));
            END IF;
        END LOOP;
    END IF;

    IF p_file_ids IS NOT NULL THEN
        FOREACH v_fid IN ARRAY p_file_ids LOOP
            UPDATE public.vault_files
            SET folder_id = p_target_folder_id, updated_at = NOW()
            WHERE file_id = v_fid AND user_id = v_uid AND state = 'ACTIVE'
            RETURNING * INTO v_file;
            IF FOUND THEN
                PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
            END IF;
        END LOOP;
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.move_vault_items(UUID[], UUID[], UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.move_vault_items(UUID[], UUID[], UUID) TO authenticated;

CREATE OR REPLACE FUNCTION public.touch_vault_file_opened(p_file_id UUID)
RETURNS TIMESTAMPTZ
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid  UUID := auth.uid();
    v_now  TIMESTAMPTZ := NOW();
    v_file public.vault_files;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    UPDATE public.vault_files
    SET last_opened_at = v_now,
        updated_at = v_now
    WHERE file_id = p_file_id AND user_id = v_uid AND state = 'ACTIVE'
    RETURNING * INTO v_file;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Active file not found' USING ERRCODE = 'P0002';
    END IF;

    PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
    RETURN v_now;
END;
$$;

REVOKE ALL ON FUNCTION public.touch_vault_file_opened(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.touch_vault_file_opened(UUID) TO authenticated;

-- ----------------------------------------------------------------------------
-- Recursive Folder Trash, File Trash, Orphan-Safe Restore, Empty Trash & Reaper
-- ----------------------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.trash_folder_recursive(p_folder_id UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid           UUID := auth.uid();
    v_now           TIMESTAMPTZ := NOW();
    v_trashed_bytes BIGINT := 0;
    v_trashed_cnt   INTEGER := 0;
    v_folder        public.vault_folders;
    v_file          public.vault_files;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    WITH RECURSIVE tree AS (
        SELECT folder_id FROM public.vault_folders
        WHERE folder_id = p_folder_id AND user_id = v_uid AND state = 'ACTIVE'
        UNION ALL
        SELECT f.folder_id FROM public.vault_folders f
        JOIN tree t ON f.parent_id = t.folder_id
        WHERE f.user_id = v_uid AND f.state = 'ACTIVE'
    ),
    upd_folders AS (
        UPDATE public.vault_folders
        SET state = 'TRASHED', trash_root_id = p_folder_id, trashed_at = v_now, updated_at = v_now
        WHERE folder_id IN (SELECT folder_id FROM tree)
        RETURNING *
    ),
    upd_files AS (
        UPDATE public.vault_files
        SET state = 'TRASHED', trash_root_id = p_folder_id, trashed_at = v_now, updated_at = v_now
        WHERE folder_id IN (SELECT folder_id FROM tree) AND state = 'ACTIVE'
        RETURNING *
    )
    SELECT COALESCE(SUM(size_bytes), 0), COUNT(*)::INTEGER
    INTO v_trashed_bytes, v_trashed_cnt
    FROM upd_files;

    IF v_trashed_bytes > 0 OR v_trashed_cnt > 0 THEN
        UPDATE public.user_quotas
        SET trash_bytes = trash_bytes + v_trashed_bytes,
            file_count = GREATEST(0, file_count - v_trashed_cnt),
            updated_at = v_now
        WHERE user_id = v_uid;
    END IF;

    FOR v_folder IN
        SELECT * FROM public.vault_folders WHERE user_id = v_uid AND trash_root_id = p_folder_id AND state = 'TRASHED'
    LOOP
        PERFORM public.append_sync_event(v_uid, 'FOLDER', 'UPSERT', v_folder.folder_id, to_jsonb(v_folder));
    END LOOP;

    FOR v_file IN
        SELECT * FROM public.vault_files WHERE user_id = v_uid AND trash_root_id = p_folder_id AND state = 'TRASHED'
    LOOP
        PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
    END LOOP;
END;
$$;

REVOKE ALL ON FUNCTION public.trash_folder_recursive(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.trash_folder_recursive(UUID) TO authenticated;

CREATE OR REPLACE FUNCTION public.trash_vault_files(p_file_ids UUID[])
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid           UUID := auth.uid();
    v_now           TIMESTAMPTZ := NOW();
    v_trashed_bytes BIGINT := 0;
    v_trashed_cnt   INTEGER := 0;
    v_file          public.vault_files;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    FOR v_file IN
        UPDATE public.vault_files
        SET state = 'TRASHED', trash_root_id = NULL, trashed_at = v_now, updated_at = v_now
        WHERE file_id = ANY(p_file_ids) AND user_id = v_uid AND state = 'ACTIVE'
        RETURNING *
    LOOP
        v_trashed_bytes := v_trashed_bytes + v_file.size_bytes;
        v_trashed_cnt := v_trashed_cnt + 1;
        PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
    END LOOP;

    IF v_trashed_bytes > 0 OR v_trashed_cnt > 0 THEN
        UPDATE public.user_quotas
        SET trash_bytes = trash_bytes + v_trashed_bytes,
            file_count = GREATEST(0, file_count - v_trashed_cnt),
            updated_at = v_now
        WHERE user_id = v_uid;
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.trash_vault_files(UUID[]) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.trash_vault_files(UUID[]) TO authenticated;

-- Restore folders (cascade by trash_root_id) and/or individual files.
-- Re-homes orphaned items whose parent folder is still TRASHED to Root (NULL)
-- and appends " (Restored)" on active name collisions.
CREATE OR REPLACE FUNCTION public.restore_vault_items(
    p_folder_ids UUID[],
    p_file_ids   UUID[]
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid            UUID := auth.uid();
    v_now            TIMESTAMPTZ := NOW();
    v_fid            UUID;
    v_target_parent  UUID;
    v_parent_active  BOOLEAN;
    v_new_name       TEXT;
    v_conflict       BOOLEAN;
    v_folder         public.vault_folders;
    v_file           public.vault_files;
    v_restored_bytes BIGINT := 0;
    v_restored_cnt   INTEGER := 0;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    -- 1. Restore selected folders and their trash_root_id cascades
    IF p_folder_ids IS NOT NULL THEN
        FOREACH v_fid IN ARRAY p_folder_ids LOOP
            SELECT * INTO v_folder FROM public.vault_folders
            WHERE folder_id = v_fid AND user_id = v_uid AND state = 'TRASHED'
            FOR UPDATE;
            IF NOT FOUND THEN CONTINUE; END IF;

            v_target_parent := v_folder.parent_id;
            IF v_target_parent IS NOT NULL THEN
                SELECT EXISTS(
                    SELECT 1 FROM public.vault_folders
                    WHERE folder_id = v_target_parent AND user_id = v_uid AND state = 'ACTIVE'
                ) INTO v_parent_active;
                IF NOT v_parent_active THEN
                    v_target_parent := NULL;
                END IF;
            END IF;

            v_new_name := v_folder.name;
            SELECT EXISTS(
                SELECT 1 FROM public.vault_folders
                WHERE user_id = v_uid AND parent_id IS NOT DISTINCT FROM v_target_parent
                  AND name = v_new_name AND state = 'ACTIVE'
            ) INTO v_conflict;
            IF v_conflict THEN
                v_new_name := left(v_folder.name, 235) || ' (Restored ' || left(v_folder.folder_id::TEXT, 4) || ')';
            END IF;

            UPDATE public.vault_folders
            SET parent_id = v_target_parent, name = v_new_name,
                state = 'ACTIVE', trash_root_id = NULL, trashed_at = NULL, updated_at = v_now
            WHERE folder_id = v_folder.folder_id
            RETURNING * INTO v_folder;
            PERFORM public.append_sync_event(v_uid, 'FOLDER', 'UPSERT', v_folder.folder_id, to_jsonb(v_folder));

            -- Restore descendant folders from the same trash cascade
            FOR v_folder IN
                UPDATE public.vault_folders
                SET state = 'ACTIVE', trash_root_id = NULL, trashed_at = NULL, updated_at = v_now
                WHERE user_id = v_uid AND trash_root_id = v_fid AND folder_id <> v_fid AND state = 'TRASHED'
                RETURNING *
            LOOP
                PERFORM public.append_sync_event(v_uid, 'FOLDER', 'UPSERT', v_folder.folder_id, to_jsonb(v_folder));
            END LOOP;

            -- Restore descendant files from the same trash cascade
            FOR v_file IN
                UPDATE public.vault_files
                SET state = 'ACTIVE', trash_root_id = NULL, trashed_at = NULL, updated_at = v_now
                WHERE user_id = v_uid AND trash_root_id = v_fid AND state = 'TRASHED'
                RETURNING *
            LOOP
                v_restored_bytes := v_restored_bytes + v_file.size_bytes;
                v_restored_cnt := v_restored_cnt + 1;
                PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
            END LOOP;
        END LOOP;
    END IF;

    -- 2. Restore individually selected files
    IF p_file_ids IS NOT NULL THEN
        FOREACH v_fid IN ARRAY p_file_ids LOOP
            SELECT * INTO v_file FROM public.vault_files
            WHERE file_id = v_fid AND user_id = v_uid AND state = 'TRASHED'
            FOR UPDATE;
            IF NOT FOUND THEN CONTINUE; END IF;

            v_target_parent := v_file.folder_id;
            IF v_target_parent IS NOT NULL THEN
                SELECT EXISTS(
                    SELECT 1 FROM public.vault_folders
                    WHERE folder_id = v_target_parent AND user_id = v_uid AND state = 'ACTIVE'
                ) INTO v_parent_active;
                IF NOT v_parent_active THEN
                    v_target_parent := NULL;
                END IF;
            END IF;

            v_new_name := v_file.name;
            SELECT EXISTS(
                SELECT 1 FROM public.vault_files
                WHERE user_id = v_uid AND folder_id IS NOT DISTINCT FROM v_target_parent
                  AND name = v_new_name AND state IN ('UPLOADING', 'ACTIVE')
            ) INTO v_conflict;
            IF v_conflict THEN
                v_new_name := left(v_file.name, 235) || ' (Restored ' || left(v_file.file_id::TEXT, 4) || ')';
            END IF;

            UPDATE public.vault_files
            SET folder_id = v_target_parent, name = v_new_name,
                state = 'ACTIVE', trash_root_id = NULL, trashed_at = NULL, updated_at = v_now
            WHERE file_id = v_file.file_id
            RETURNING * INTO v_file;

            v_restored_bytes := v_restored_bytes + v_file.size_bytes;
            v_restored_cnt := v_restored_cnt + 1;
            PERFORM public.append_sync_event(v_uid, 'FILE', 'UPSERT', v_file.file_id, to_jsonb(v_file));
        END LOOP;
    END IF;

    IF v_restored_bytes > 0 OR v_restored_cnt > 0 THEN
        UPDATE public.user_quotas
        SET trash_bytes = GREATEST(0, trash_bytes - v_restored_bytes),
            file_count = file_count + v_restored_cnt,
            updated_at = v_now
        WHERE user_id = v_uid;
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.restore_vault_items(UUID[], UUID[]) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.restore_vault_items(UUID[], UUID[]) TO authenticated;

-- Cryptographic Erasure: permanently deletes TRASHED rows & wrapped DEKs
CREATE OR REPLACE FUNCTION public.empty_vault_trash()
RETURNS BIGINT
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_freed_bytes BIGINT := 0;
    v_file        public.vault_files;
    v_folder      public.vault_folders;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    FOR v_file IN
        DELETE FROM public.vault_files
        WHERE user_id = v_uid AND state = 'TRASHED'
        RETURNING *
    LOOP
        v_freed_bytes := v_freed_bytes + v_file.size_bytes;
        PERFORM public.append_sync_event(v_uid, 'FILE', 'DELETE', v_file.file_id, NULL);
    END LOOP;

    FOR v_folder IN
        DELETE FROM public.vault_folders
        WHERE user_id = v_uid AND state = 'TRASHED'
        RETURNING *
    LOOP
        PERFORM public.append_sync_event(v_uid, 'FOLDER', 'DELETE', v_folder.folder_id, NULL);
    END LOOP;

    UPDATE public.user_quotas
    SET used_bytes = GREATEST(0, used_bytes - v_freed_bytes),
        trash_bytes = 0,
        updated_at = NOW()
    WHERE user_id = v_uid;

    RETURN v_freed_bytes;
END;
$$;

REVOKE ALL ON FUNCTION public.empty_vault_trash() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.empty_vault_trash() TO authenticated;

-- Daily pg_cron Reaper: reclaim abandoned in_flight_bytes after 48h lease expiry
CREATE OR REPLACE FUNCTION public.reap_abandoned_vault_uploads()
RETURNS INTEGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_reaped INTEGER := 0;
BEGIN
    WITH expired AS (
        DELETE FROM public.vault_files
        WHERE state = 'UPLOADING' AND upload_expires_at < NOW()
        RETURNING user_id, size_bytes
    ),
    agg AS (
        SELECT user_id, SUM(size_bytes)::BIGINT AS leaked_bytes
        FROM expired
        GROUP BY user_id
    ),
    upd AS (
        UPDATE public.user_quotas q
        SET in_flight_bytes = GREATEST(0, q.in_flight_bytes - a.leaked_bytes),
            updated_at = NOW()
        FROM agg a
        WHERE q.user_id = a.user_id
        RETURNING q.user_id
    )
    SELECT (SELECT COUNT(*)::INTEGER FROM expired) INTO v_reaped;

    RETURN v_reaped;
END;
$$;

REVOKE ALL ON FUNCTION public.reap_abandoned_vault_uploads() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reap_abandoned_vault_uploads() TO service_role;

-- Schedule daily reaper via pg_cron (idempotent replace)
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_cron') THEN
        PERFORM cron.unschedule('reap_abandoned_vault_uploads_daily')
        WHERE EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'reap_abandoned_vault_uploads_daily');

        PERFORM cron.schedule(
            'reap_abandoned_vault_uploads_daily',
            '15 3 * * *',
            $cron$SELECT public.reap_abandoned_vault_uploads();$cron$
        );
    END IF;
END;
$$;
