-- Allow clients to supply a deterministic UUIDv4 file_id on reserve_vault_upload
-- so zero-knowledge wrapped_dek_b64 AAD ("vault-dek-v1:<file_id>") binds to the
-- exact file_id persisted in public.vault_files.

DROP FUNCTION IF EXISTS public.reserve_vault_upload(
    UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB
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
    p_blake3_hex     TEXT,
    p_media_meta     JSONB DEFAULT NULL,
    p_file_id        UUID DEFAULT NULL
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
        file_id, user_id, folder_id, name, version, size_bytes, mime_type, media_category,
        crypto_version, chunk_size, chunk_count, frame_size, wrapped_dek_b64,
        media_meta_json, blake3_hex, state, upload_expires_at
    ) VALUES (
        COALESCE(p_file_id, gen_random_uuid()),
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

REVOKE ALL ON FUNCTION public.reserve_vault_upload(
    UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB, UUID
) FROM PUBLIC, anon;

GRANT EXECUTE ON FUNCTION public.reserve_vault_upload(
    UUID, TEXT, BIGINT, TEXT, TEXT, INTEGER, INTEGER, INTEGER, TEXT, TEXT, JSONB, UUID
) TO authenticated;
