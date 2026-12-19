-- ============================================================================
-- Plane H: Fix runtime SQL errors (42883, 23514, 42P10)
-- ============================================================================
-- 1. Fixes SQLSTATE 42883 ("function uuid_generate_v4() does not exist" and the
--    follow-on "function gen_random_bytes(integer) does not exist") in
--    public.create_blend_invite and private._apply_single_blend_slate, both of
--    which pin search_path = public, private, pg_temp (excluding Supabase's
--    extensions schema where uuid-ossp and pgcrypto live).
-- 2. Fixes SQLSTATE 23514 (chk_playlists_by requires char_length(modified_by)
--    >= 1) in public.create_blend_invite by setting modified_by = 'plane_h'
--    when creating a pending Blend playlist, matching _apply_single_blend_slate.
-- 3. Fixes SQLSTATE 42P10 ("for SELECT DISTINCT, ORDER BY expressions must
--    appear in select list") in public.accept_blend_invite by ordering the
--    deduplicated member UUIDs in an outer SELECT.
--
-- Also keeps v_raw_token at 48 lowercase hex chars so accept_blend_invite
-- never mistakes it for a pre-hashed 64-char sha256 hex digest.
-- Uses a fresh timestamp to avoid colliding with 20261217010000
-- (s29_get_server_time_ms) in supabase_migrations.schema_migrations.
-- ============================================================================

CREATE OR REPLACE FUNCTION private._apply_single_blend_slate(
    p_playlist_id    UUID,
    p_expected_epoch BIGINT,
    p_tracks         JSONB,
    p_overlay_v1     JSONB,
    p_match_pct      INTEGER,
    p_computed_by    TEXT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_owner_id     UUID;
    v_new_epoch    BIGINT;
    v_new_head_seq BIGINT;
    v_hlc          BIGINT;
    v_base62       TEXT := '0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz';
    v_idx          INTEGER := 0;
    v_item         JSONB;
    v_video_id     TEXT;
    v_sort_key     TEXT;
    v_added_by     UUID;
    v_track_ids    TEXT[] := ARRAY[]::TEXT[];
BEGIN
    IF p_tracks IS NULL OR jsonb_typeof(p_tracks) <> 'array' OR jsonb_array_length(p_tracks) = 0 THEN
        RETURN jsonb_build_object('status', 'INVALID_SLATE');
    END IF;
    IF jsonb_array_length(p_tracks) > 62 THEN
        RETURN jsonb_build_object('status', 'INVALID_SLATE_LENGTH');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    -- Lock playlists BEFORE blend_sessions to match accept_blend_invite/leave_blend lock order (zero 40P01).
    SELECT user_id, head_seq + 1
    INTO v_owner_id, v_new_head_seq
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    UPDATE public.blend_sessions
    SET blend_epoch       = blend_epoch + 1,
        match_pct         = p_match_pct,
        overlay_v1        = COALESCE(p_overlay_v1, '{"v":1}'::jsonb),
        last_assembled_at = now(),
        last_computed_by  = p_computed_by,
        updated_at        = now()
    WHERE playlist_id = p_playlist_id
      AND status = 'active'
      AND blend_epoch = p_expected_epoch
    RETURNING blend_epoch INTO v_new_epoch;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'EPOCH_CONFLICT');
    END IF;

    v_hlc := private._plane_g_server_hlc(p_playlist_id);

    -- Remove previous Blend tracks before seeding deterministic A0..Az slate
    DELETE FROM public.playlist_tracks
    WHERE playlist_id = p_playlist_id;

    FOR v_item IN SELECT value FROM jsonb_array_elements(p_tracks)
    LOOP
        v_video_id := v_item->>'video_id';
        IF v_video_id IS NULL OR v_video_id !~ '^[A-Za-z0-9_-]{11}$' THEN
            RAISE EXCEPTION 'INVALID_VIDEO_ID: %', COALESCE(v_video_id, '<null>');
        END IF;

        v_sort_key := 'A' || substr(v_base62, v_idx + 1, 1);
        v_added_by := COALESCE(NULLIF(v_item->>'primary_contributor', '')::UUID, v_owner_id);
        v_track_ids := array_append(v_track_ids, v_video_id);

        -- Monotonic track_index seed (authority = 50, never clobbering 100/200)
        INSERT INTO public.track_index (
            id, source, external_id, title, artist_name, album_name,
            duration_sec, thumb_url, metadata_authority, metadata_quality, enrichment_status
        )
        VALUES (
            'yt:' || v_video_id,
            'yt',
            v_video_id,
            COALESCE(NULLIF(trim(v_item->>'title'), ''), 'Unknown Track'),
            NULLIF(trim(v_item->>'artist_name'), ''),
            NULLIF(trim(v_item->>'album_name'), ''),
            NULLIF((v_item->>'duration_sec')::INTEGER, 0),
            NULLIF(trim(v_item->>'thumb_url'), ''),
            50,
            70,
            'partial'
        )
        ON CONFLICT (source, external_id) DO UPDATE
        SET title              = EXCLUDED.title,
            artist_name        = COALESCE(EXCLUDED.artist_name, public.track_index.artist_name),
            album_name         = COALESCE(EXCLUDED.album_name, public.track_index.album_name),
            duration_sec       = COALESCE(EXCLUDED.duration_sec, public.track_index.duration_sec),
            thumb_url          = COALESCE(EXCLUDED.thumb_url, public.track_index.thumb_url),
            metadata_authority = 50,
            metadata_quality   = GREATEST(public.track_index.metadata_quality, 70),
            enrichment_status  = 'partial',
            updated_at         = now()
        WHERE public.track_index.metadata_authority < 50;

        INSERT INTO public.playlist_tracks (
            playlist_id, user_id, track_id, sort_key, entry_epoch,
            added_by, added_at, modified_hlc, modified_by, deleted
        )
        VALUES (
            p_playlist_id,
            v_owner_id,
            v_video_id,
            v_sort_key,
            v_new_head_seq,
            v_added_by,
            now(),
            v_hlc,
            'plane_h',
            FALSE
        );

        v_idx := v_idx + 1;
    END LOOP;

    -- Rolling 3-day impression ledger
    DELETE FROM public.blend_impression_history
    WHERE playlist_id = p_playlist_id
      AND last_served_date < (CURRENT_DATE - 4);

    INSERT INTO public.blend_impression_history (playlist_id, track_id, last_served_date, serve_streak)
    SELECT p_playlist_id, tid, CURRENT_DATE, 1
    FROM unnest(v_track_ids) AS tid
    ON CONFLICT (playlist_id, track_id) DO UPDATE
    SET serve_streak = CASE
            WHEN public.blend_impression_history.last_served_date = CURRENT_DATE
                THEN public.blend_impression_history.serve_streak
            WHEN public.blend_impression_history.last_served_date >= (CURRENT_DATE - 1)
                THEN public.blend_impression_history.serve_streak + 1
            ELSE 1
        END,
        last_served_date = CURRENT_DATE;

    -- Compact oplog to 1 anchor row and bump head_seq (fires tg_plane_g_broadcast_head_seq)
    DELETE FROM public.playlist_oplog
    WHERE playlist_id = p_playlist_id;

    INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, payload)
    VALUES (
        p_playlist_id,
        v_new_head_seq,
        gen_random_uuid(),
        v_owner_id,
        'meta_updated',
        jsonb_build_object('blend_epoch', v_new_epoch, 'snapshot_required', TRUE)
    );

    UPDATE public.playlists
    SET is_collaborative = TRUE,
        head_seq         = v_new_head_seq,
        modified_hlc     = v_hlc,
        updated_at       = now()
    WHERE id = p_playlist_id;

    RETURN jsonb_build_object(
        'status', 'OK',
        'playlist_id', p_playlist_id::TEXT,
        'blend_epoch', v_new_epoch,
        'head_seq', v_new_head_seq::TEXT
    );
END;
$$;

REVOKE ALL ON FUNCTION private._apply_single_blend_slate(UUID, BIGINT, JSONB, JSONB, INTEGER, TEXT)
    FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION public.create_blend_invite(
    p_playlist_id UUID DEFAULT NULL,
    p_ttl_days    INTEGER DEFAULT 7,
    p_max_uses    INTEGER DEFAULT 4,
    p_token_hash  TEXT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid          UUID := auth.uid();
    v_playlist_id  UUID := p_playlist_id;
    v_raw_token    TEXT;
    v_token_hash   TEXT;
    v_invite_id    UUID;
    v_expires_at   TIMESTAMPTZ := now() + (LEAST(GREATEST(COALESCE(p_ttl_days, 7), 1), 30) || ' days')::INTERVAL;
    v_members      UUID[];
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    IF v_playlist_id IS NULL THEN
        v_playlist_id := gen_random_uuid();
        INSERT INTO public.playlists (
            id, user_id, name, is_public, is_collaborative, playlist_kind, member_count, head_seq, modified_hlc, modified_by
        )
        VALUES (
            v_playlist_id, v_uid, 'Blend', FALSE, FALSE, 'blend', 1, 0, private._plane_g_server_hlc(v_playlist_id), 'plane_h'
        );
        INSERT INTO public.blend_sessions (playlist_id, status, member_set_hash, blend_epoch)
        VALUES (v_playlist_id, 'pending', NULL, 0);
    ELSE
        IF private.playlist_role(v_playlist_id) IS NULL THEN
            RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
        END IF;
        IF NOT EXISTS (
            SELECT 1 FROM public.playlists WHERE id = v_playlist_id AND playlist_kind = 'blend' AND NOT deleted
        ) THEN
            RETURN jsonb_build_object('status', 'NOT_A_BLEND');
        END IF;
        v_members := private._blend_active_participants(v_playlist_id);
        IF cardinality(v_members) >= 5 THEN
            RETURN jsonb_build_object('status', 'BLEND_CAP_REACHED');
        END IF;
    END IF;

    IF p_token_hash IS NOT NULL AND char_length(p_token_hash) = 64 THEN
        v_token_hash := p_token_hash;
    ELSE
        -- 48 hex chars from built-in CSPRNG UUIDv4 (avoids pgcrypto search_path dependency and 64-char hash branch)
        v_raw_token := substr(replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', ''), 1, 48);
        v_token_hash := encode(sha256(convert_to(v_raw_token, 'UTF8')), 'hex');
    END IF;

    INSERT INTO public.playlist_invites (
        playlist_id, inviter_id, role, token_hash, status, expires_at, max_uses
    )
    VALUES (
        v_playlist_id, v_uid, 'viewer', v_token_hash, 'pending', v_expires_at, LEAST(GREATEST(COALESCE(p_max_uses, 4), 1), 4)
    )
    RETURNING id INTO v_invite_id;

    RETURN jsonb_build_object(
        'status', 'OK',
        'playlist_id', v_playlist_id::TEXT,
        'invite_id', v_invite_id::TEXT,
        'raw_token', v_raw_token,
        'expires_at', v_expires_at
    );
END;
$$;

REVOKE ALL ON FUNCTION public.create_blend_invite(UUID, INTEGER, INTEGER, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_blend_invite(UUID, INTEGER, INTEGER, TEXT) TO authenticated;

CREATE OR REPLACE FUNCTION public.accept_blend_invite(p_raw_token TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid          UUID := auth.uid();
    v_token_hash   TEXT;
    v_inv          RECORD;
    v_pl           RECORD;
    v_bs           RECORD;
    v_members      UUID[];
    v_hash         TEXT;
    v_existing_id  UUID;
    v_new_epoch    BIGINT;
    v_new_seq      BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF p_raw_token IS NULL OR trim(p_raw_token) = '' THEN
        RETURN jsonb_build_object('status', 'INVITE_INVALID');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    -- Support either raw token or pre-hashed 64-char sha256 hex
    IF p_raw_token ~ '^[0-9a-f]{64}$' THEN
        v_token_hash := p_raw_token;
    ELSE
        v_token_hash := encode(sha256(convert_to(p_raw_token, 'UTF8')), 'hex');
    END IF;

    SELECT * INTO v_inv
    FROM public.playlist_invites
    WHERE token_hash = v_token_hash
    FOR UPDATE;

    IF NOT FOUND OR v_inv.status <> 'pending' OR v_inv.expires_at <= now() THEN
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;
    IF v_inv.max_uses IS NOT NULL AND v_inv.used_count >= v_inv.max_uses THEN
        RETURN jsonb_build_object('status', 'INVITE_EXHAUSTED');
    END IF;

    SELECT * INTO v_pl
    FROM public.playlists
    WHERE id = v_inv.playlist_id
    FOR UPDATE;

    IF NOT FOUND OR v_pl.deleted OR v_pl.playlist_kind <> 'blend' THEN
        RETURN jsonb_build_object('status', 'INVITE_INVALID');
    END IF;

    SELECT * INTO v_bs
    FROM public.blend_sessions
    WHERE playlist_id = v_pl.id
    FOR UPDATE;

    v_members := private._blend_active_participants(v_pl.id);
    IF v_uid = ANY(v_members) THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER', 'playlist_id', v_pl.id::TEXT);
    END IF;

    v_members := ARRAY(
        SELECT u
        FROM (SELECT DISTINCT u FROM unnest(array_append(v_members, v_uid)) AS u) s
        ORDER BY u::text
    );
    IF cardinality(v_members) > 5 THEN
        RETURN jsonb_build_object('status', 'BLEND_CAP_REACHED');
    END IF;

    v_hash := private._compute_blend_member_hash(v_members);

    SELECT playlist_id INTO v_existing_id
    FROM public.blend_sessions
    WHERE status = 'active'
      AND member_set_hash = v_hash
    LIMIT 1;

    IF v_existing_id IS NOT NULL THEN
        UPDATE public.playlist_invites
        SET used_count = used_count + 1,
            status = CASE WHEN max_uses IS NOT NULL AND used_count + 1 >= max_uses THEN 'accepted' ELSE status END
        WHERE id = v_inv.id;

        IF v_bs.status = 'pending' THEN
            UPDATE public.playlists SET deleted = TRUE, deleted_at = now() WHERE id = v_pl.id;
            UPDATE public.blend_sessions SET status = 'archived', updated_at = now() WHERE playlist_id = v_pl.id;
        END IF;

        RETURN jsonb_build_object(
            'status', 'REDIRECTED_EXISTING',
            'playlist_id', v_existing_id::TEXT,
            'requires_assembly', FALSE
        );
    END IF;

    v_new_seq := v_pl.head_seq + 1;

    INSERT INTO public.playlist_members (playlist_id, user_id, role, added_by, joined_at, removed_at, updated_seq)
    VALUES (v_pl.id, v_uid, 'viewer', v_inv.inviter_id, now(), NULL, v_new_seq)
    ON CONFLICT (playlist_id, user_id) DO UPDATE
    SET removed_at  = NULL,
        role        = 'viewer',
        updated_seq = v_new_seq;

    UPDATE public.playlist_invites
    SET used_count = used_count + 1,
        status = CASE WHEN max_uses IS NOT NULL AND used_count + 1 >= max_uses THEN 'accepted' ELSE status END
    WHERE id = v_inv.id;

    UPDATE public.playlists
    SET is_collaborative = TRUE,
        member_count     = cardinality(v_members),
        name             = private._format_blend_title(v_members),
        head_seq         = v_new_seq,
        modified_hlc     = private._plane_g_server_hlc(v_pl.id),
        updated_at       = now()
    WHERE id = v_pl.id;

    UPDATE public.blend_sessions
    SET status          = 'active',
        member_set_hash = v_hash,
        blend_epoch     = blend_epoch + 1,
        updated_at      = now()
    WHERE playlist_id = v_pl.id
    RETURNING blend_epoch INTO v_new_epoch;

    RETURN jsonb_build_object(
        'status', 'ACCEPTED_NEEDS_ASSEMBLY',
        'playlist_id', v_pl.id::TEXT,
        'blend_epoch', v_new_epoch
    );
END;
$$;

REVOKE ALL ON FUNCTION public.accept_blend_invite(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_blend_invite(TEXT) TO authenticated;
