-- ============================================================================
-- Plane H: Streamify Blend Control Plane & Ledger (v30, B2)
-- ============================================================================
-- Adds playlist_kind ('standard' | 'blend'), user_taste_heads, blend_sessions
-- (2..5 member cap, member_set_hash 1-per-group uniqueness, blend_epoch CAS),
-- blend_track_vetoes, blend_impression_history, storage bucket RLS for
-- taste-capsules / ml-artifacts, and read-only Plane G fencing.
-- ============================================================================

-- 1. Extend public.playlists with playlist_kind
ALTER TABLE public.playlists
    ADD COLUMN IF NOT EXISTS playlist_kind TEXT NOT NULL DEFAULT 'standard'
    CHECK (playlist_kind IN ('standard', 'blend'));

-- 2. User Taste Heads (~100 bytes/user)
CREATE TABLE IF NOT EXISTS public.user_taste_heads (
    user_id        UUID        PRIMARY KEY REFERENCES public.profiles(id) ON DELETE CASCADE,
    capsule_rev    BIGINT      NOT NULL CHECK (capsule_rev >= 0),
    capsule_sha256 TEXT        NOT NULL CHECK (char_length(capsule_sha256) = 64),
    storage_path   TEXT        NOT NULL,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE public.user_taste_heads ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.user_taste_heads FORCE ROW LEVEL SECURITY;
REVOKE ALL ON public.user_taste_heads FROM PUBLIC, anon, authenticated;
GRANT SELECT ON public.user_taste_heads TO authenticated;

DROP POLICY IF EXISTS user_taste_heads_select_self ON public.user_taste_heads;
CREATE POLICY user_taste_heads_select_self ON public.user_taste_heads
    FOR SELECT TO authenticated
    USING (user_id = (SELECT auth.uid()));

-- 3. Blend Sessions Ledger
CREATE TABLE IF NOT EXISTS public.blend_sessions (
    playlist_id       UUID        PRIMARY KEY REFERENCES public.playlists(id) ON DELETE CASCADE,
    status            TEXT        NOT NULL DEFAULT 'pending'
                                  CHECK (status IN ('pending', 'active', 'archived')),
    member_set_hash   TEXT        CHECK (member_set_hash IS NULL OR char_length(member_set_hash) = 64),
    blend_epoch       BIGINT      NOT NULL DEFAULT 0 CHECK (blend_epoch >= 0),
    match_pct         SMALLINT    CHECK (match_pct IS NULL OR match_pct BETWEEN 0 AND 100),
    overlay_v1        JSONB       NOT NULL DEFAULT '{"v":1}'::jsonb,
    last_assembled_at TIMESTAMPTZ,
    last_opened_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    last_computed_by  TEXT        CHECK (last_computed_by IS NULL OR last_computed_by IN ('client_b3', 'batch_b4')),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT chk_active_blend_has_hash CHECK (status <> 'active' OR member_set_hash IS NOT NULL)
);

-- Enforces strictly 1 active Blend per exact 2..5 friend set
CREATE UNIQUE INDEX IF NOT EXISTS uq_blend_sessions_active_members
    ON public.blend_sessions (member_set_hash)
    WHERE status = 'active';

CREATE INDEX IF NOT EXISTS idx_blend_sessions_batch_active
    ON public.blend_sessions (last_opened_at DESC)
    WHERE status = 'active';

-- 4. Per-Blend Track Vetoes ("Hide from Blend") & Rolling 3-Day Impression History
CREATE TABLE IF NOT EXISTS public.blend_track_vetoes (
    playlist_id UUID        NOT NULL REFERENCES public.playlists(id) ON DELETE CASCADE,
    user_id     UUID        NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    track_id    TEXT        NOT NULL CHECK (track_id ~ '^[A-Za-z0-9_-]{11}$'),
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (playlist_id, user_id, track_id)
);

CREATE TABLE IF NOT EXISTS public.blend_impression_history (
    playlist_id      UUID     NOT NULL REFERENCES public.playlists(id) ON DELETE CASCADE,
    track_id         TEXT     NOT NULL CHECK (track_id ~ '^[A-Za-z0-9_-]{11}$'),
    last_served_date DATE     NOT NULL DEFAULT CURRENT_DATE,
    serve_streak     SMALLINT NOT NULL DEFAULT 1,
    PRIMARY KEY (playlist_id, track_id)
);

ALTER TABLE public.blend_sessions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.blend_sessions FORCE ROW LEVEL SECURITY;
ALTER TABLE public.blend_track_vetoes ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.blend_track_vetoes FORCE ROW LEVEL SECURITY;
ALTER TABLE public.blend_impression_history ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.blend_impression_history FORCE ROW LEVEL SECURITY;

REVOKE ALL ON public.blend_sessions, public.blend_track_vetoes, public.blend_impression_history
    FROM PUBLIC, anon, authenticated;
GRANT SELECT ON public.blend_sessions, public.blend_track_vetoes TO authenticated;

DROP POLICY IF EXISTS blend_sessions_select_member ON public.blend_sessions;
CREATE POLICY blend_sessions_select_member ON public.blend_sessions
    FOR SELECT TO authenticated
    USING (private.playlist_role(playlist_id) IN ('owner', 'editor', 'viewer'));

DROP POLICY IF EXISTS blend_vetoes_select_member ON public.blend_track_vetoes;
CREATE POLICY blend_vetoes_select_member ON public.blend_track_vetoes
    FOR SELECT TO authenticated
    USING (private.playlist_role(playlist_id) IN ('owner', 'editor', 'viewer'));

-- 5. Private Helpers & Storage Bucket Policies
CREATE OR REPLACE FUNCTION private._compute_blend_member_hash(p_member_ids UUID[])
RETURNS TEXT
LANGUAGE sql
IMMUTABLE
STRICT
PARALLEL SAFE
AS $$
    SELECT encode(
        sha256(
            convert_to(
                array_to_string(
                    ARRAY(SELECT DISTINCT u::text FROM unnest(p_member_ids) AS u ORDER BY 1),
                    '|'
                ),
                'UTF8'
            )
        ),
        'hex'
    );
$$;

CREATE OR REPLACE FUNCTION private.shares_active_blend_with(p_target_uid UUID)
RETURNS BOOLEAN
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT (SELECT auth.uid()) = p_target_uid
    OR EXISTS (
        SELECT 1
        FROM public.blend_sessions bs
        JOIN public.playlists p ON p.id = bs.playlist_id
        WHERE bs.status = 'active'
          AND NOT p.deleted
          AND p.playlist_kind = 'blend'
          AND (
              p.user_id = (SELECT auth.uid())
              OR EXISTS (
                  SELECT 1 FROM public.playlist_members pm1
                  WHERE pm1.playlist_id = p.id
                    AND pm1.user_id = (SELECT auth.uid())
                    AND pm1.removed_at IS NULL
              )
          )
          AND (
              p.user_id = p_target_uid
              OR EXISTS (
                  SELECT 1 FROM public.playlist_members pm2
                  WHERE pm2.playlist_id = p.id
                    AND pm2.user_id = p_target_uid
                    AND pm2.removed_at IS NULL
              )
          )
    );
$$;

REVOKE ALL ON FUNCTION private._compute_blend_member_hash(UUID[]) FROM PUBLIC, anon;
REVOKE ALL ON FUNCTION private.shares_active_blend_with(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION private.shares_active_blend_with(UUID) TO authenticated;

CREATE OR REPLACE FUNCTION private._blend_active_participants(p_playlist_id UUID)
RETURNS UUID[]
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT COALESCE(ARRAY(
        SELECT uid
        FROM (
            SELECT p.user_id AS uid
            FROM public.playlists p
            WHERE p.id = p_playlist_id
            UNION
            SELECT pm.user_id AS uid
            FROM public.playlist_members pm
            WHERE pm.playlist_id = p_playlist_id
              AND pm.removed_at IS NULL
        ) sub
        ORDER BY uid::text
    ), ARRAY[]::UUID[]);
$$;

CREATE OR REPLACE FUNCTION private._format_blend_title(p_member_ids UUID[])
RETURNS TEXT
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_names TEXT[];
    v_cnt   INTEGER;
BEGIN
    SELECT ARRAY(
        SELECT COALESCE(NULLIF(trim(pr.display_name), ''), 'Friend')
        FROM unnest(p_member_ids) WITH ORDINALITY AS u(uid, ord)
        LEFT JOIN public.profiles pr ON pr.id = u.uid
        ORDER BY u.ord
    ) INTO v_names;

    v_cnt := COALESCE(array_length(v_names, 1), 0);
    IF v_cnt = 0 THEN
        RETURN 'Blend';
    ELSIF v_cnt = 1 THEN
        RETURN v_names[1] || ' Blend';
    ELSIF v_cnt = 2 THEN
        RETURN v_names[1] || ' + ' || v_names[2];
    ELSE
        RETURN v_names[1] || ', ' || v_names[2] || ' + ' || (v_cnt - 2)::TEXT;
    END IF;
END;
$$;

REVOKE ALL ON FUNCTION private._blend_active_participants(UUID) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION private._format_blend_title(UUID[]) FROM PUBLIC, anon, authenticated;

-- Storage Buckets: taste-capsules (160 KB cap) & ml-artifacts (50 MB cap, service_role only)
-- Guarded for CI Postgres containers where Supabase `storage` schema is absent.
DO $storage$
BEGIN
    IF to_regclass('storage.buckets') IS NOT NULL
       AND to_regclass('storage.objects') IS NOT NULL THEN
        INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
        VALUES
            ('taste-capsules', 'taste-capsules', FALSE, 163840, ARRAY['application/gzip', 'application/octet-stream']),
            ('ml-artifacts',   'ml-artifacts',   FALSE, 52428800, ARRAY['application/octet-stream'])
        ON CONFLICT (id) DO NOTHING;

        EXECUTE 'DROP POLICY IF EXISTS taste_capsules_owner_write ON storage.objects';
        EXECUTE $pol$
            CREATE POLICY taste_capsules_owner_write ON storage.objects
                FOR ALL TO authenticated
                USING (bucket_id = 'taste-capsules' AND (storage.foldername(name))[1] = (SELECT auth.uid())::text)
                WITH CHECK (bucket_id = 'taste-capsules' AND (storage.foldername(name))[1] = (SELECT auth.uid())::text)
        $pol$;

        EXECUTE 'DROP POLICY IF EXISTS taste_capsules_blend_peer_read ON storage.objects';
        EXECUTE $pol$
            CREATE POLICY taste_capsules_blend_peer_read ON storage.objects
                FOR SELECT TO authenticated
                USING (
                    bucket_id = 'taste-capsules'
                    AND private.shares_active_blend_with(((storage.foldername(name))[1])::uuid)
                )
        $pol$;
    END IF;
END;
$storage$;

-- 6. Shared Core Slate Applicator (used by both client Day-1 B3 and nightly batch B4)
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
        uuid_generate_v4(),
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

-- 7. Public Plane H RPCs
CREATE OR REPLACE FUNCTION public.upsert_taste_head(
    p_capsule_rev  BIGINT,
    p_sha256       TEXT,
    p_storage_path TEXT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid           UUID := auth.uid();
    v_expected_path TEXT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF p_capsule_rev < 0 OR p_sha256 IS NULL OR char_length(p_sha256) <> 64 THEN
        RETURN jsonb_build_object('status', 'INVALID_ARGUMENT');
    END IF;
    v_expected_path := v_uid::TEXT || '/v1.json.gz';
    IF p_storage_path IS DISTINCT FROM v_expected_path THEN
        RETURN jsonb_build_object('status', 'FORBIDDEN_PATH');
    END IF;

    INSERT INTO public.user_taste_heads (user_id, capsule_rev, capsule_sha256, storage_path, updated_at)
    VALUES (v_uid, p_capsule_rev, p_sha256, v_expected_path, now())
    ON CONFLICT (user_id) DO UPDATE
    SET capsule_rev    = EXCLUDED.capsule_rev,
        capsule_sha256 = EXCLUDED.capsule_sha256,
        storage_path   = EXCLUDED.storage_path,
        updated_at     = now()
    WHERE EXCLUDED.capsule_rev >= public.user_taste_heads.capsule_rev;

    RETURN jsonb_build_object('status', 'OK');
END;
$$;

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
        v_playlist_id := uuid_generate_v4();
        INSERT INTO public.playlists (
            id, user_id, name, is_public, is_collaborative, playlist_kind, member_count, head_seq, modified_hlc
        )
        VALUES (
            v_playlist_id, v_uid, 'Blend', FALSE, FALSE, 'blend', 1, 0, private._plane_g_server_hlc(v_playlist_id)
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
        v_raw_token := encode(gen_random_bytes(24), 'hex');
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

    v_members := ARRAY(SELECT DISTINCT u FROM unnest(array_append(v_members, v_uid)) AS u ORDER BY u::text);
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

CREATE OR REPLACE FUNCTION public.leave_blend(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_pl          RECORD;
    v_remaining   UUID[];
    v_new_owner   UUID;
    v_new_hash    TEXT;
    v_existing_id UUID;
    v_new_epoch   BIGINT;
    v_new_seq     BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    PERFORM set_config('streamify.plane_g_active', 'true', TRUE);

    SELECT * INTO v_pl
    FROM public.playlists
    WHERE id = p_playlist_id AND playlist_kind = 'blend'
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_A_BLEND');
    END IF;

    IF private.playlist_role(p_playlist_id) IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    v_remaining := ARRAY(
        SELECT u FROM unnest(private._blend_active_participants(p_playlist_id)) AS u
        WHERE u <> v_uid
        ORDER BY u::text
    );

    IF cardinality(v_remaining) < 2 THEN
        UPDATE public.playlists
        SET deleted = TRUE, deleted_at = now(), updated_at = now()
        WHERE id = p_playlist_id;
        UPDATE public.blend_sessions
        SET status = 'archived', updated_at = now()
        WHERE playlist_id = p_playlist_id;
        RETURN jsonb_build_object('status', 'ARCHIVED');
    END IF;

    v_new_hash := private._compute_blend_member_hash(v_remaining);
    SELECT playlist_id INTO v_existing_id
    FROM public.blend_sessions
    WHERE status = 'active'
      AND member_set_hash = v_new_hash
      AND playlist_id <> p_playlist_id
    LIMIT 1;

    IF v_existing_id IS NOT NULL THEN
        UPDATE public.playlists
        SET deleted = TRUE, deleted_at = now(), updated_at = now()
        WHERE id = p_playlist_id;
        UPDATE public.blend_sessions
        SET status = 'archived', updated_at = now()
        WHERE playlist_id = p_playlist_id;
        RETURN jsonb_build_object('status', 'ARCHIVED_DUPLICATE', 'redirect_playlist_id', v_existing_id::TEXT);
    END IF;

    v_new_seq := v_pl.head_seq + 1;

    IF v_pl.user_id = v_uid THEN
        SELECT pm.user_id INTO v_new_owner
        FROM public.playlist_members pm
        WHERE pm.playlist_id = p_playlist_id
          AND pm.removed_at IS NULL
          AND pm.user_id <> v_uid
        ORDER BY pm.joined_at ASC
        LIMIT 1;

        DELETE FROM public.playlist_members
        WHERE playlist_id = p_playlist_id AND user_id = v_new_owner;

        UPDATE public.playlists
        SET user_id      = v_new_owner,
            member_count = cardinality(v_remaining),
            name         = private._format_blend_title(v_remaining),
            head_seq     = v_new_seq,
            modified_hlc = private._plane_g_server_hlc(p_playlist_id),
            updated_at   = now()
        WHERE id = p_playlist_id;

        UPDATE public.playlist_tracks
        SET user_id = v_new_owner
        WHERE playlist_id = p_playlist_id;
    ELSE
        UPDATE public.playlist_members
        SET removed_at = now(), updated_seq = v_new_seq
        WHERE playlist_id = p_playlist_id AND user_id = v_uid;

        UPDATE public.playlists
        SET member_count = cardinality(v_remaining),
            name         = private._format_blend_title(v_remaining),
            head_seq     = v_new_seq,
            modified_hlc = private._plane_g_server_hlc(p_playlist_id),
            updated_at   = now()
        WHERE id = p_playlist_id;
    END IF;

    UPDATE public.blend_sessions
    SET member_set_hash = v_new_hash,
        blend_epoch     = blend_epoch + 1,
        updated_at      = now()
    WHERE playlist_id = p_playlist_id
    RETURNING blend_epoch INTO v_new_epoch;

    RETURN jsonb_build_object(
        'status', 'LEFT_NEEDS_ASSEMBLY',
        'playlist_id', p_playlist_id::TEXT,
        'blend_epoch', v_new_epoch
    );
END;
$$;

CREATE OR REPLACE FUNCTION public.prepare_blend_assembly(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid       UUID := auth.uid();
    v_bs        RECORD;
    v_members   JSONB;
    v_history   JSONB;
    v_vetoes    JSONB;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF private.playlist_role(p_playlist_id) IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    SELECT * INTO v_bs
    FROM public.blend_sessions
    WHERE playlist_id = p_playlist_id AND status = 'active';

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_ACTIVE_BLEND');
    END IF;

    SELECT COALESCE(jsonb_agg(
        jsonb_build_object(
            'user_id', u.uid::TEXT,
            'display_name', pr.display_name,
            'avatar_url', pr.avatar_url,
            'capsule_rev', th.capsule_rev,
            'storage_path', th.storage_path
        ) ORDER BY u.uid::text
    ), '[]'::jsonb)
    INTO v_members
    FROM unnest(private._blend_active_participants(p_playlist_id)) AS u(uid)
    LEFT JOIN public.profiles pr ON pr.id = u.uid
    LEFT JOIN public.user_taste_heads th ON th.user_id = u.uid;

    SELECT COALESCE(jsonb_agg(
        jsonb_build_object(
            'track_id', ih.track_id,
            'last_served_date', ih.last_served_date::TEXT,
            'serve_streak', ih.serve_streak
        )
    ), '[]'::jsonb)
    INTO v_history
    FROM public.blend_impression_history ih
    WHERE ih.playlist_id = p_playlist_id
      AND ih.last_served_date >= (CURRENT_DATE - 3);

    SELECT COALESCE(jsonb_agg(DISTINCT bv.track_id), '[]'::jsonb)
    INTO v_vetoes
    FROM public.blend_track_vetoes bv
    WHERE bv.playlist_id = p_playlist_id;

    RETURN jsonb_build_object(
        'status', 'OK',
        'playlist_id', p_playlist_id::TEXT,
        'blend_epoch', v_bs.blend_epoch,
        'member_set_hash', v_bs.member_set_hash,
        'members', v_members,
        'impression_history', v_history,
        'vetoed_track_ids', v_vetoes
    );
END;
$$;

CREATE OR REPLACE FUNCTION public.commit_blend_slate(
    p_playlist_id    UUID,
    p_expected_epoch BIGINT,
    p_tracks         JSONB,
    p_overlay_v1     JSONB,
    p_match_pct      INTEGER
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid UUID := auth.uid();
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF private.playlist_role(p_playlist_id) IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;
    RETURN private._apply_single_blend_slate(
        p_playlist_id    => p_playlist_id,
        p_expected_epoch => p_expected_epoch,
        p_tracks         => p_tracks,
        p_overlay_v1     => p_overlay_v1,
        p_match_pct      => p_match_pct,
        p_computed_by    => 'client_b3'
    );
END;
$$;

CREATE OR REPLACE FUNCTION public.veto_blend_track(
    p_playlist_id UUID,
    p_track_id    TEXT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid UUID := auth.uid();
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF private.playlist_role(p_playlist_id) IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;
    IF p_track_id IS NULL OR p_track_id !~ '^[A-Za-z0-9_-]{11}$' THEN
        RETURN jsonb_build_object('status', 'INVALID_TRACK_ID');
    END IF;

    INSERT INTO public.blend_track_vetoes (playlist_id, user_id, track_id)
    VALUES (p_playlist_id, v_uid, p_track_id)
    ON CONFLICT DO NOTHING;

    RETURN jsonb_build_object('status', 'OK');
END;
$$;

CREATE OR REPLACE FUNCTION public.touch_blend_opened(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid UUID := auth.uid();
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;
    IF private.playlist_role(p_playlist_id) IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    UPDATE public.blend_sessions
    SET last_opened_at = now()
    WHERE playlist_id = p_playlist_id
      AND status = 'active'
      AND last_opened_at < (now() - INTERVAL '12 hours');

    RETURN jsonb_build_object('status', 'OK');
END;
$$;

-- Daily B4 Batch Commit (service_role only)
CREATE OR REPLACE FUNCTION private.apply_daily_blend_batch(p_batch JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_entry   JSONB;
    v_res     JSONB;
    v_applied INTEGER := 0;
    v_stale   INTEGER := 0;
BEGIN
    IF p_batch IS NULL OR jsonb_typeof(p_batch) <> 'array' THEN
        RETURN jsonb_build_object('status', 'INVALID_BATCH');
    END IF;

    FOR v_entry IN SELECT value FROM jsonb_array_elements(p_batch)
    LOOP
        v_res := private._apply_single_blend_slate(
            p_playlist_id    => (v_entry->>'playlist_id')::UUID,
            p_expected_epoch => (v_entry->>'expected_blend_epoch')::BIGINT,
            p_tracks         => v_entry->'tracks',
            p_overlay_v1     => v_entry->'overlay_v1',
            p_match_pct      => (v_entry->>'match_pct')::INTEGER,
            p_computed_by    => 'batch_b4'
        );
        IF v_res->>'status' = 'OK' THEN
            v_applied := v_applied + 1;
        ELSE
            v_stale := v_stale + 1;
        END IF;
    END LOOP;

    RETURN jsonb_build_object('status', 'OK', 'applied', v_applied, 'skipped_stale', v_stale);
END;
$$;

REVOKE ALL ON FUNCTION public.upsert_taste_head(BIGINT, TEXT, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.upsert_taste_head(BIGINT, TEXT, TEXT) TO authenticated;
REVOKE ALL ON FUNCTION public.create_blend_invite(UUID, INTEGER, INTEGER, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_blend_invite(UUID, INTEGER, INTEGER, TEXT) TO authenticated;
REVOKE ALL ON FUNCTION public.accept_blend_invite(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_blend_invite(TEXT) TO authenticated;
REVOKE ALL ON FUNCTION public.leave_blend(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.leave_blend(UUID) TO authenticated;
REVOKE ALL ON FUNCTION public.prepare_blend_assembly(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.prepare_blend_assembly(UUID) TO authenticated;
REVOKE ALL ON FUNCTION public.commit_blend_slate(UUID, BIGINT, JSONB, JSONB, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.commit_blend_slate(UUID, BIGINT, JSONB, JSONB, INTEGER) TO authenticated;
REVOKE ALL ON FUNCTION public.veto_blend_track(UUID, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.veto_blend_track(UUID, TEXT) TO authenticated;
REVOKE ALL ON FUNCTION public.touch_blend_opened(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.touch_blend_opened(UUID) TO authenticated;
REVOKE ALL ON FUNCTION private.apply_daily_blend_batch(JSONB) FROM PUBLIC, anon, authenticated;

-- 8. Plane G Hardening: Expose playlist_kind, Force SEQ_EXPIRED, Fence Mutations
CREATE OR REPLACE FUNCTION public.pull_playlist_snapshot(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid      UUID := auth.uid();
    v_role     TEXT;
    v_playlist RECORD;
    v_members  JSONB;
    v_tracks   JSONB;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    v_role := private.playlist_role(p_playlist_id);
    IF v_role IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    SELECT p.*, pr.display_name AS owner_display_name, pr.avatar_url AS owner_avatar_url
    INTO v_playlist
    FROM public.playlists p
    LEFT JOIN public.profiles pr ON pr.id = p.user_id
    WHERE p.id = p_playlist_id;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    SELECT COALESCE(jsonb_agg(
        jsonb_build_object(
            'user_id', m.user_id::TEXT,
            'role', m.role,
            'display_name', pr.display_name,
            'avatar_url', pr.avatar_url,
            'added_by', m.added_by::TEXT,
            'joined_at', m.joined_at
        ) ORDER BY m.joined_at ASC
    ), '[]'::jsonb)
    INTO v_members
    FROM public.playlist_members m
    LEFT JOIN public.profiles pr ON pr.id = m.user_id
    WHERE m.playlist_id = p_playlist_id
      AND m.removed_at IS NULL;

    SELECT COALESCE(jsonb_agg(
        jsonb_build_object(
            'track_id', t.track_id,
            'sort_key', t.sort_key,
            'entry_epoch', t.entry_epoch::TEXT,
            'added_by', t.added_by::TEXT,
            'added_at', t.added_at,
            'modified_hlc', t.modified_hlc::TEXT,
            'modified_by', t.modified_by
        ) ORDER BY t.sort_key COLLATE "C", t.track_id
    ), '[]'::jsonb)
    INTO v_tracks
    FROM public.playlist_tracks t
    WHERE t.playlist_id = p_playlist_id
      AND NOT t.deleted;

    RETURN jsonb_build_object(
        'status', 'OK',
        'role', v_role,
        'snapshot_seq', v_playlist.head_seq::TEXT,
        'playlist', jsonb_build_object(
            'id', v_playlist.id::TEXT,
            'owner_id', v_playlist.user_id::TEXT,
            'owner_display_name', v_playlist.owner_display_name,
            'owner_avatar_url', v_playlist.owner_avatar_url,
            'name', v_playlist.name,
            'description', v_playlist.description,
            'cover_url', v_playlist.cover_url,
            'is_public', v_playlist.is_public,
            'is_collaborative', v_playlist.is_collaborative,
            'playlist_kind', v_playlist.playlist_kind,
            'member_count', v_playlist.member_count,
            'youtube_playlist_id', v_playlist.youtube_playlist_id,
            'deleted', v_playlist.deleted,
            'deleted_at', v_playlist.deleted_at
        ),
        'members', v_members,
        'tracks', v_tracks
    );
END;
$$;

-- Guard legacy writes on pending or active Blend playlists
CREATE OR REPLACE FUNCTION public._plane_g_guard_legacy_playlist_write()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    IF TG_TABLE_NAME = 'playlists' THEN
        IF (OLD.is_collaborative OR OLD.playlist_kind = 'blend')
            AND current_setting('streamify.plane_g_active', TRUE) IS DISTINCT FROM 'true' THEN
            RAISE EXCEPTION 'UPGRADE_REQUIRED: collaborative/blend playlists require Plane G/H'
                USING ERRCODE = 'P0001';
        END IF;
    ELSIF TG_TABLE_NAME = 'playlist_tracks' THEN
        IF EXISTS (
            SELECT 1 FROM public.playlists p
            WHERE p.id = COALESCE(NEW.playlist_id, OLD.playlist_id) AND (p.is_collaborative OR p.playlist_kind = 'blend')
        ) AND current_setting('streamify.plane_g_active', TRUE) IS DISTINCT FROM 'true' THEN
            RAISE EXCEPTION 'UPGRADE_REQUIRED: collaborative/blend playlists require Plane G/H'
                USING ERRCODE = 'P0001';
        END IF;
        IF TG_OP = 'DELETE' THEN
            RETURN OLD;
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_plane_g_guard_legacy_playlists ON public.playlists;
CREATE TRIGGER trg_plane_g_guard_legacy_playlists
    BEFORE UPDATE ON public.playlists
    FOR EACH ROW
    EXECUTE FUNCTION public._plane_g_guard_legacy_playlist_write();

DROP TRIGGER IF EXISTS trg_plane_g_guard_legacy_playlist_tracks ON public.playlist_tracks;
CREATE TRIGGER trg_plane_g_guard_legacy_playlist_tracks
    BEFORE INSERT OR UPDATE OR DELETE ON public.playlist_tracks
    FOR EACH ROW
    EXECUTE FUNCTION public._plane_g_guard_legacy_playlist_write();

-- Inject Blend read-only / USE_BLEND_RPC / SEQ_EXPIRED guards into Plane G RPCs
DO $$
DECLARE
    v_fn      TEXT;
    v_def     TEXT;
    v_patched TEXT;
BEGIN
    -- 1) pull_playlist_delta: always return SEQ_EXPIRED when p_since_seq < head_seq for Blend
    SELECT pg_get_functiondef('public.pull_playlist_delta(uuid, bigint, integer)'::regprocedure) INTO v_def;
    IF position('playlist_kind = ''blend''' IN v_def) = 0 THEN
        v_patched := replace(
            v_def,
            'IF p_since_seq < v_head_seq THEN',
            'IF p_since_seq < v_head_seq THEN
        IF EXISTS (SELECT 1 FROM public.playlists WHERE id = p_playlist_id AND playlist_kind = ''blend'') THEN
            RETURN jsonb_build_object(''status'', ''SEQ_EXPIRED'', ''head_seq'', v_head_seq::TEXT, ''min_available_seq'', v_head_seq::TEXT);
        END IF;'
        );
        IF position('playlist_kind = ''blend''' IN v_patched) = 0 THEN
            RAISE EXCEPTION 'Plane H patch did not match pull_playlist_delta';
        END IF;
        EXECUTE v_patched;
    END IF;

    -- 2) push_playlist_ops: reject all user mutations on Blend
    SELECT pg_get_functiondef('public.push_playlist_ops(uuid, text, jsonb)'::regprocedure) INTO v_def;
    IF position('BLEND_READ_ONLY' IN v_def) = 0 THEN
        v_patched := replace(
            v_def,
            'v_role := private.playlist_role(p_playlist_id);',
            'IF EXISTS (SELECT 1 FROM public.playlists WHERE id = p_playlist_id AND playlist_kind = ''blend'') THEN
        RETURN jsonb_build_object(''status'', ''BLEND_READ_ONLY'');
    END IF;
    v_role := private.playlist_role(p_playlist_id);'
        );
        IF position('BLEND_READ_ONLY' IN v_patched) = 0 THEN
            RAISE EXCEPTION 'Plane H patch did not match push_playlist_ops';
        END IF;
        EXECUTE v_patched;
    END IF;

    -- 3) set_member_role, remove_member, leave_playlist, create_playlist_invite: USE_BLEND_RPC
    FOREACH v_fn IN ARRAY ARRAY[
        'public.set_member_role(uuid, uuid, text)',
        'public.remove_member(uuid, uuid, boolean)',
        'public.leave_playlist(uuid)',
        'public.create_playlist_invite(uuid, text, integer, integer, text)'
    ]
    LOOP
        SELECT pg_get_functiondef(v_fn::regprocedure) INTO v_def;
        IF position('USE_BLEND_RPC' IN v_def) = 0 THEN
            v_patched := replace(
                v_def,
                '    IF v_uid IS NULL THEN
        RETURN jsonb_build_object(''status'', ''UNAUTHORIZED'');
    END IF;',
                '    IF v_uid IS NULL THEN
        RETURN jsonb_build_object(''status'', ''UNAUTHORIZED'');
    END IF;

    IF EXISTS (SELECT 1 FROM public.playlists WHERE id = p_playlist_id AND playlist_kind = ''blend'') THEN
        RETURN jsonb_build_object(''status'', ''USE_BLEND_RPC'');
    END IF;'
            );
            IF position('USE_BLEND_RPC' IN v_patched) = 0 THEN
                RAISE EXCEPTION 'Plane H USE_BLEND_RPC patch did not match %', v_fn;
            END IF;
            EXECUTE v_patched;
        END IF;
    END LOOP;

    -- 4) accept_playlist_invite: preserve INVITE_NOT_FOUND and return USE_BLEND_RPC when invite targets a Blend
    SELECT pg_get_functiondef('public.accept_playlist_invite(text)'::regprocedure) INTO v_def;
    IF position('USE_BLEND_RPC' IN v_def) = 0 THEN
        v_patched := replace(
            v_def,
            '        RETURN jsonb_build_object(''status'', ''INVITE_NOT_FOUND'');
    END IF;',
            '        RETURN jsonb_build_object(''status'', ''INVITE_NOT_FOUND'');
    END IF;

    IF EXISTS (SELECT 1 FROM public.playlists WHERE id = v_inv.playlist_id AND playlist_kind = ''blend'') THEN
        RETURN jsonb_build_object(''status'', ''USE_BLEND_RPC'');
    END IF;'
        );
        IF position('USE_BLEND_RPC' IN v_patched) = 0 THEN
            RAISE EXCEPTION 'Plane H USE_BLEND_RPC patch did not match accept_playlist_invite';
        END IF;
        EXECUTE v_patched;
    END IF;
END $$;
