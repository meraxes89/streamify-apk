-- Vault V3.1: Idempotent upload reservation, deferred BLAKE3 commit, and immediate abort.
-- 1. Allow ABORTED state on public.vault_files and add vault_orphan_assets GC queue.
-- 2. Lock user_quotas FOR UPDATE first in reserve/commit/abort to eliminate deadlocks.
-- 3. Make reserve_vault_upload idempotent on p_file_id (no vault_files_pkey crash or double in_flight_bytes).
-- 4. Allow commit_vault_file to finalize blake3_hex computed via 64 MiB subtree folding.
-- 5. Add abort_vault_upload to immediately reclaim in_flight_bytes and queue orphan assets.

ALTER TABLE public.vault_files
    DROP CONSTRAINT IF EXISTS vault_files_state_check;

ALTER TABLE public.vault_files
    ADD CONSTRAINT vault_files_state_check
    CHECK (state IN ('UPLOADING', 'ACTIVE', 'TRASHED', 'DELETED', 'ABORTED'));

CREATE TABLE IF NOT EXISTS public.vault_orphan_assets (
    orphan_id      BIGSERIAL PRIMARY KEY,
    file_id        UUID NOT NULL,
    asset_manifest JSONB NOT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at   TIMESTAMPTZ
);

ALTER TABLE public.vault_orphan_assets ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.vault_orphan_assets FORCE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.vault_orphan_assets FROM PUBLIC, anon, authenticated;
GRANT ALL ON TABLE public.vault_orphan_assets TO service_role;

-- Drop previous signature because return TABLE gains `status TEXT`
DROP FUNCTION IF EXISTS public.reserve_vault_upload(
    UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB, UUID
);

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
    p_blake3_hex     TEXT DEFAULT '',
    p_media_meta     JSONB DEFAULT NULL,
    p_file_id        UUID DEFAULT NULL
)
RETURNS TABLE(file_id UUID, version INTEGER, upload_expires_at TIMESTAMPTZ, status TEXT)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_clean_name TEXT := public.validate_vault_name(p_name);
    v_quota      public.user_quotas;
    v_existing   public.vault_files;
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

    -- Always lock user_quotas first to establish a strict global lock order
    INSERT INTO public.user_quotas (user_id) VALUES (v_uid) ON CONFLICT (user_id) DO NOTHING;
    SELECT * INTO v_quota FROM public.user_quotas WHERE user_id = v_uid FOR UPDATE;

    IF p_file_id IS NOT NULL THEN
        SELECT * INTO v_existing
        FROM public.vault_files f
        WHERE f.file_id = p_file_id AND f.user_id = v_uid
        FOR UPDATE;

        IF FOUND THEN
            IF v_existing.state = 'ACTIVE' THEN
                RETURN QUERY SELECT v_existing.file_id, v_existing.version, COALESCE(v_existing.upload_expires_at, v_exp), 'ALREADY_ACTIVE'::TEXT;
                RETURN;
            ELSIF v_existing.state = 'ABORTED' THEN
                RAISE EXCEPTION 'VAULT_UPLOAD_ABORTED: file_id % cannot be reused', p_file_id USING ERRCODE = 'P0001';
            ELSIF v_existing.state = 'UPLOADING' THEN
                IF v_existing.size_bytes <> p_size_bytes OR v_existing.wrapped_dek_b64 <> p_wrapped_dek THEN
                    RAISE EXCEPTION 'VAULT_INVARIANT_VIOLATION: size or DEK mismatch on retry' USING ERRCODE = '22023';
                END IF;

                UPDATE public.vault_files
                SET upload_expires_at = v_exp,
                    updated_at = NOW()
                WHERE vault_files.file_id = p_file_id;

                RETURN QUERY SELECT v_existing.file_id, v_existing.version, v_exp, 'RESUMED'::TEXT;
                RETURN;
            ELSE
                RAISE EXCEPTION 'Cannot reserve file_id % in state %', p_file_id, v_existing.state USING ERRCODE = '22023';
            END IF;
        END IF;
    END IF;

    IF (v_quota.used_bytes + v_quota.in_flight_bytes + p_size_bytes) > v_quota.quota_bytes THEN
        RAISE EXCEPTION 'Storage quota exceeded' USING ERRCODE = '53100';
    END IF;

    INSERT INTO public.vault_files (
        file_id, user_id, folder_id, name, version, size_bytes, mime_type, media_category,
        crypto_version, chunk_size, chunk_count, frame_size, wrapped_dek_b64,
        media_meta_json, blake3_hex, state, upload_expires_at
    ) VALUES (
        COALESCE(p_file_id, gen_random_uuid()),
        v_uid, p_folder_id, v_clean_name, 1, p_size_bytes, p_mime_type, p_media_category,
        1, p_chunk_size, p_chunk_count, p_frame_size, p_wrapped_dek,
        p_media_meta, COALESCE(p_blake3_hex, ''), 'UPLOADING', v_exp
    )
    RETURNING vault_files.file_id, vault_files.version INTO v_file_id, v_ver;

    UPDATE public.user_quotas
    SET in_flight_bytes = in_flight_bytes + p_size_bytes,
        updated_at = NOW()
    WHERE user_id = v_uid;

    RETURN QUERY SELECT v_file_id, v_ver, v_exp, 'RESERVED'::TEXT;
END;
$$;

REVOKE ALL ON FUNCTION public.reserve_vault_upload(
    UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB, UUID
) FROM PUBLIC, anon;

GRANT EXECUTE ON FUNCTION public.reserve_vault_upload(
    UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB, UUID
) TO authenticated;

-- Update commit_vault_file to lock user_quotas first and accept final blake3_hex
DROP FUNCTION IF EXISTS public.commit_vault_file(UUID, BIGINT, TEXT, BIGINT, INTEGER);

CREATE OR REPLACE FUNCTION public.commit_vault_file(
    p_file_id           UUID,
    p_thumb_release_pk  BIGINT DEFAULT NULL,
    p_thumb_asset_id    TEXT DEFAULT NULL,
    p_thumb_pack_offset BIGINT DEFAULT NULL,
    p_thumb_stored_size INTEGER DEFAULT NULL,
    p_blake3_hex        TEXT DEFAULT NULL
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

    -- Lock user_quotas first to match reserve/abort lock ordering
    PERFORM 1 FROM public.user_quotas WHERE user_id = v_uid FOR UPDATE;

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
        blake3_hex = COALESCE(NULLIF(p_blake3_hex, ''), blake3_hex),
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

REVOKE ALL ON FUNCTION public.commit_vault_file(UUID, BIGINT, TEXT, BIGINT, INTEGER, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.commit_vault_file(UUID, BIGINT, TEXT, BIGINT, INTEGER, TEXT) TO authenticated;

-- Immediate abort: reclaims in_flight_bytes and queues uploaded assets for background deletion
CREATE OR REPLACE FUNCTION public.abort_vault_upload(
    p_file_id         UUID,
    p_uploaded_assets JSONB DEFAULT '[]'::JSONB
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid  UUID := auth.uid();
    v_file public.vault_files;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'Not authenticated' USING ERRCODE = '42501';
    END IF;

    PERFORM 1 FROM public.user_quotas WHERE user_id = v_uid FOR UPDATE;

    SELECT * INTO v_file
    FROM public.vault_files
    WHERE file_id = p_file_id AND user_id = v_uid
    FOR UPDATE;

    IF NOT FOUND OR v_file.state <> 'UPLOADING' THEN
        RETURN FALSE;
    END IF;

    UPDATE public.vault_files
    SET state = 'ABORTED',
        upload_expires_at = NULL,
        updated_at = NOW()
    WHERE file_id = p_file_id;

    UPDATE public.user_quotas
    SET in_flight_bytes = GREATEST(0, in_flight_bytes - v_file.size_bytes),
        updated_at = NOW()
    WHERE user_id = v_uid;

    IF p_uploaded_assets IS NOT NULL AND jsonb_array_length(p_uploaded_assets) > 0 THEN
        INSERT INTO public.vault_orphan_assets (file_id, asset_manifest, created_at)
        VALUES (p_file_id, p_uploaded_assets, NOW());
    END IF;

    RETURN TRUE;
END;
$$;

REVOKE ALL ON FUNCTION public.abort_vault_upload(UUID, JSONB) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.abort_vault_upload(UUID, JSONB) TO authenticated;
