-- ============================================================================
-- Plane G: Unified Per-Playlist Aggregate Sync & Collaboration (S29, ADR-036)
-- ============================================================================
-- Unifies solo and collaborative playlists on a single per-playlist monotonic
-- log (playlists.head_seq + playlist_oplog) with O(1) per-playlist locking,
-- entry_epoch anti-ABA move protection, server-atomic Base62 key rebalancing,
-- fragment-token invites with sanitized preview isolation, and strict
-- server-authoritative FORCE RLS.
-- ============================================================================

-- 1. Private helper schema
CREATE SCHEMA IF NOT EXISTS private;
REVOKE ALL ON SCHEMA private FROM PUBLIC, anon;
GRANT USAGE ON SCHEMA private TO authenticated;

-- 2. Extend existing playlists & playlist_tracks tables
ALTER TABLE public.playlists
    ADD COLUMN IF NOT EXISTS head_seq BIGINT NOT NULL DEFAULT 0,
    ADD COLUMN IF NOT EXISTS member_count INTEGER NOT NULL DEFAULT 1;

UPDATE public.playlists
SET is_collaborative = FALSE
WHERE is_collaborative IS NULL;

ALTER TABLE public.playlists
    ALTER COLUMN is_collaborative SET DEFAULT FALSE,
    ALTER COLUMN is_collaborative SET NOT NULL;

ALTER TABLE public.playlists
    DROP COLUMN IF EXISTS collaborator_ids;

ALTER TABLE public.playlist_tracks
    ADD COLUMN IF NOT EXISTS entry_epoch BIGINT NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_playlist_tracks_order
    ON public.playlist_tracks (playlist_id, (sort_key COLLATE "C"), track_id)
    WHERE NOT deleted;

-- 3. New Plane G tables
CREATE TABLE IF NOT EXISTS public.playlist_members (
    playlist_id  UUID        NOT NULL REFERENCES public.playlists(id) ON DELETE CASCADE,
    user_id      UUID        NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
    role         TEXT        NOT NULL CHECK (role IN ('editor', 'viewer')),
    added_by     UUID        REFERENCES public.profiles(id),
    joined_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    removed_at   TIMESTAMPTZ,
    updated_seq  BIGINT      NOT NULL DEFAULT 0,
    PRIMARY KEY (playlist_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_playlist_members_active_user
    ON public.playlist_members (user_id, playlist_id)
    WHERE removed_at IS NULL;

CREATE TABLE IF NOT EXISTS public.playlist_invites (
    id              UUID        PRIMARY KEY DEFAULT uuid_generate_v4(),
    playlist_id     UUID        NOT NULL REFERENCES public.playlists(id) ON DELETE CASCADE,
    inviter_id      UUID        NOT NULL REFERENCES public.profiles(id),
    invitee_user_id UUID        REFERENCES public.profiles(id),
    role            TEXT        NOT NULL CHECK (role IN ('editor', 'viewer')),
    token_hash      TEXT        NOT NULL UNIQUE,
    status          TEXT        NOT NULL DEFAULT 'pending'
                                CHECK (status IN ('pending', 'accepted', 'declined', 'revoked', 'expired')),
    expires_at      TIMESTAMPTZ NOT NULL,
    max_uses        INTEGER     CHECK (max_uses IS NULL OR max_uses BETWEEN 1 AND 1000),
    used_count      INTEGER     NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_playlist_invites_pending_target
    ON public.playlist_invites (playlist_id, invitee_user_id)
    WHERE status = 'pending' AND invitee_user_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_playlist_invites_playlist
    ON public.playlist_invites (playlist_id, status);

CREATE TABLE IF NOT EXISTS public.playlist_oplog (
    playlist_id  UUID        NOT NULL REFERENCES public.playlists(id) ON DELETE CASCADE,
    seq          BIGINT      NOT NULL,
    mutation_id  UUID,
    actor_id     UUID,
    op_kind      TEXT        NOT NULL CHECK (op_kind IN (
                                'meta_updated',
                                'playlist_deleted',
                                'playlist_restored',
                                'track_added',
                                'track_moved',
                                'track_removed',
                                'tracks_bulk_added',
                                'order_rebalanced',
                                'member_joined',
                                'member_left',
                                'member_removed',
                                'member_role_changed',
                                'member_tracks_removed'
                             )),
    target_key   TEXT        NOT NULL DEFAULT '',
    payload      JSONB       NOT NULL DEFAULT '{}'::jsonb,
    occurred_hlc BIGINT      NOT NULL DEFAULT 0,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (playlist_id, seq)
);

CREATE UNIQUE INDEX IF NOT EXISTS uq_playlist_oplog_mutation_id
    ON public.playlist_oplog (mutation_id)
    WHERE mutation_id IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_playlist_oplog_created_at
    ON public.playlist_oplog (created_at);

CREATE TABLE IF NOT EXISTS public.collab_rate_limits (
    user_id      UUID        NOT NULL,
    action       TEXT        NOT NULL,
    window_hour  TIMESTAMPTZ NOT NULL,
    call_count   INTEGER     NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id, action, window_hour)
);

CREATE TABLE IF NOT EXISTS public.playlist_reports (
    id           UUID        PRIMARY KEY DEFAULT uuid_generate_v4(),
    playlist_id  UUID        NOT NULL REFERENCES public.playlists(id) ON DELETE CASCADE,
    reporter_id  UUID        NOT NULL REFERENCES public.profiles(id),
    reason       TEXT        NOT NULL,
    details      TEXT        NOT NULL DEFAULT '',
    created_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 4. Lock down table privileges and enable FORCE RLS
ALTER TABLE public.playlist_members   ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.playlist_members   FORCE ROW LEVEL SECURITY;
ALTER TABLE public.playlist_invites   ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.playlist_invites   FORCE ROW LEVEL SECURITY;
ALTER TABLE public.playlist_oplog     ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.playlist_oplog     FORCE ROW LEVEL SECURITY;
ALTER TABLE public.collab_rate_limits ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.collab_rate_limits FORCE ROW LEVEL SECURITY;
ALTER TABLE public.playlist_reports   ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.playlist_reports   FORCE ROW LEVEL SECURITY;

REVOKE ALL ON public.playlist_members   FROM PUBLIC, anon, authenticated;
REVOKE ALL ON public.playlist_invites   FROM PUBLIC, anon, authenticated;
REVOKE ALL ON public.playlist_oplog     FROM PUBLIC, anon, authenticated;
REVOKE ALL ON public.collab_rate_limits FROM PUBLIC, anon, authenticated;
REVOKE ALL ON public.playlist_reports   FROM PUBLIC, anon, authenticated;

GRANT SELECT ON public.playlist_members TO authenticated;
GRANT SELECT ON public.playlist_invites TO authenticated;
GRANT SELECT ON public.playlist_oplog   TO authenticated;
GRANT SELECT ON public.playlist_reports TO authenticated;

-- 5. Recursion-safe role helper
CREATE OR REPLACE FUNCTION private.playlist_role(p_playlist_id UUID)
RETURNS TEXT
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid       UUID := auth.uid();
    v_owner_id  UUID;
    v_is_public BOOLEAN;
    v_deleted   BOOLEAN;
    v_role      TEXT;
BEGIN
    IF v_uid IS NULL OR p_playlist_id IS NULL THEN
        RETURN NULL;
    END IF;

    SELECT user_id, is_public, deleted
    INTO v_owner_id, v_is_public, v_deleted
    FROM public.playlists
    WHERE id = p_playlist_id;

    IF NOT FOUND THEN
        RETURN NULL;
    END IF;

    IF v_owner_id = v_uid THEN
        RETURN 'owner';
    END IF;

    SELECT m.role
    INTO v_role
    FROM public.playlist_members m
    WHERE m.playlist_id = p_playlist_id
      AND m.user_id = v_uid
      AND m.removed_at IS NULL;

    IF FOUND THEN
        RETURN v_role;
    END IF;

    IF v_is_public AND NOT v_deleted THEN
        RETURN 'public';
    END IF;

    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION private.playlist_role(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION private.playlist_role(UUID) TO authenticated;

-- 6. RLS SELECT policies using private.playlist_role
DROP POLICY IF EXISTS playlists_select_own ON public.playlists;
CREATE POLICY playlists_select_own ON public.playlists
    FOR SELECT TO authenticated
    USING (private.playlist_role(id) IS NOT NULL);

DROP POLICY IF EXISTS playlist_tracks_select_own ON public.playlist_tracks;
CREATE POLICY playlist_tracks_select_own ON public.playlist_tracks
    FOR SELECT TO authenticated
    USING (private.playlist_role(playlist_id) IS NOT NULL);

DROP POLICY IF EXISTS playlist_members_select_member ON public.playlist_members;
CREATE POLICY playlist_members_select_member ON public.playlist_members
    FOR SELECT TO authenticated
    USING (private.playlist_role(playlist_id) IN ('owner', 'editor', 'viewer'));

DROP POLICY IF EXISTS playlist_invites_select_owner ON public.playlist_invites;
CREATE POLICY playlist_invites_select_owner ON public.playlist_invites
    FOR SELECT TO authenticated
    USING (private.playlist_role(playlist_id) = 'owner');

DROP POLICY IF EXISTS playlist_oplog_select_reader ON public.playlist_oplog;
CREATE POLICY playlist_oplog_select_reader ON public.playlist_oplog
    FOR SELECT TO authenticated
    USING (private.playlist_role(playlist_id) IS NOT NULL);

DROP POLICY IF EXISTS playlist_reports_select_admin_or_reporter ON public.playlist_reports;
CREATE POLICY playlist_reports_select_admin_or_reporter ON public.playlist_reports
    FOR SELECT TO authenticated
    USING (reporter_id = (SELECT auth.uid()) OR public.is_admin());

-- 7. Internal helpers (not callable by clients)
CREATE OR REPLACE FUNCTION private._plane_g_recompute_collab(p_playlist_id UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_active_members INTEGER;
    v_active_invites INTEGER;
BEGIN
    SELECT count(*)::INTEGER
    INTO v_active_members
    FROM public.playlist_members
    WHERE playlist_id = p_playlist_id
      AND removed_at IS NULL;

    SELECT count(*)::INTEGER
    INTO v_active_invites
    FROM public.playlist_invites
    WHERE playlist_id = p_playlist_id
      AND status = 'pending'
      AND expires_at > now()
      AND (max_uses IS NULL OR used_count < max_uses);

    UPDATE public.playlists
    SET member_count     = 1 + v_active_members,
        is_collaborative = (v_active_members > 0 OR v_active_invites > 0),
        updated_at       = now()
    WHERE id = p_playlist_id;
END;
$$;

REVOKE ALL ON FUNCTION private._plane_g_recompute_collab(UUID) FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION private._plane_g_check_rate_limit(
    p_user_id      UUID,
    p_action       TEXT,
    p_max_per_hour INTEGER
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_window TIMESTAMPTZ := date_trunc('hour', clock_timestamp());
    v_count  INTEGER;
BEGIN
    INSERT INTO public.collab_rate_limits (user_id, action, window_hour, call_count)
    VALUES (p_user_id, p_action, v_window, 1)
    ON CONFLICT (user_id, action, window_hour)
    DO UPDATE SET call_count = collab_rate_limits.call_count + 1
    RETURNING call_count INTO v_count;

    RETURN v_count <= p_max_per_hour;
END;
$$;

REVOKE ALL ON FUNCTION private._plane_g_check_rate_limit(UUID, TEXT, INTEGER) FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION private._plane_g_server_hlc(p_playlist_id UUID)
RETURNS BIGINT
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
    SELECT GREATEST(
        COALESCE((SELECT MAX(modified_hlc) FROM public.playlist_tracks WHERE playlist_id = p_playlist_id), 0) + 1,
        ((EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT) << 22
    );
$$;

REVOKE ALL ON FUNCTION private._plane_g_server_hlc(UUID) FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION private._plane_g_base62_4(p_val INTEGER)
RETURNS TEXT
LANGUAGE sql
IMMUTABLE
AS $$
    SELECT
        substr('0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz', ((p_val / 238328) % 62) + 1, 1) ||
        substr('0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz', ((p_val / 3844) % 62) + 1, 1) ||
        substr('0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz', ((p_val / 62) % 62) + 1, 1) ||
        substr('0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz', (p_val % 62) + 1, 1);
$$;

REVOKE ALL ON FUNCTION private._plane_g_base62_4(INTEGER) FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION private._plane_g_rebalance_keys(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_total      INTEGER;
    v_step       INTEGER;
    v_idx        INTEGER := 0;
    v_key        TEXT;
    v_map        JSONB := '{}'::jsonb;
    v_hlc        BIGINT := private._plane_g_server_hlc(p_playlist_id);
    v_rec        RECORD;
BEGIN
    SELECT count(*)::INTEGER
    INTO v_total
    FROM public.playlist_tracks
    WHERE playlist_id = p_playlist_id AND NOT deleted;

    IF v_total = 0 THEN
        RETURN v_map;
    END IF;

    -- 62^4 = 14,776,336 total slots; keep a clean margin at both ends.
    v_step := GREATEST(1, 14000000 / (v_total + 1));

    FOR v_rec IN
        SELECT track_id
        FROM public.playlist_tracks
        WHERE playlist_id = p_playlist_id AND NOT deleted
        ORDER BY sort_key COLLATE "C", track_id
    LOOP
        v_idx := v_idx + 1;
        v_key := private._plane_g_base62_4(v_idx * v_step);

        UPDATE public.playlist_tracks
        SET sort_key     = v_key,
            modified_hlc = v_hlc,
            modified_by  = 'server',
            updated_at   = now()
        WHERE playlist_id = p_playlist_id AND track_id = v_rec.track_id;

        v_map := v_map || jsonb_build_object(v_rec.track_id, v_key);
    END LOOP;

    RETURN v_map;
END;
$$;

REVOKE ALL ON FUNCTION private._plane_g_rebalance_keys(UUID) FROM PUBLIC, anon, authenticated;

-- 8. Plane G Public RPCs
CREATE OR REPLACE FUNCTION public.sync_playlist_heads()
RETURNS JSONB
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid   UUID := auth.uid();
    v_heads JSONB;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT COALESCE(jsonb_agg(row_json ORDER BY sort_ts DESC), '[]'::jsonb)
    INTO v_heads
    FROM (
        SELECT
            jsonb_build_object(
                'playlist_id', p.id::TEXT,
                'head_seq', p.head_seq::TEXT,
                'role', CASE WHEN p.user_id = v_uid THEN 'owner' ELSE m.role END,
                'is_collaborative', p.is_collaborative,
                'deleted', p.deleted,
                'member_count', p.member_count
            ) AS row_json,
            p.updated_at AS sort_ts
        FROM public.playlists p
        LEFT JOIN public.playlist_members m
            ON m.playlist_id = p.id
           AND m.user_id = v_uid
           AND m.removed_at IS NULL
        WHERE (p.user_id = v_uid OR m.user_id IS NOT NULL)
          AND (NOT p.deleted OR p.deleted_at > now() - INTERVAL '30 days')
    ) sub;

    RETURN jsonb_build_object(
        'status', 'OK',
        'min_contract_version', 1,
        'server_time_ms', ((EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT)::TEXT,
        'heads', v_heads
    );
END;
$$;

REVOKE ALL ON FUNCTION public.sync_playlist_heads() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.sync_playlist_heads() TO authenticated;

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

REVOKE ALL ON FUNCTION public.pull_playlist_snapshot(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.pull_playlist_snapshot(UUID) TO authenticated;

CREATE OR REPLACE FUNCTION public.pull_playlist_delta(
    p_playlist_id UUID,
    p_since_seq   BIGINT,
    p_limit       INTEGER DEFAULT 500
)
RETURNS JSONB
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid       UUID := auth.uid();
    v_role      TEXT;
    v_head_seq  BIGINT;
    v_min_seq   BIGINT;
    v_eff_limit INTEGER := LEAST(GREATEST(COALESCE(p_limit, 500), 1), 500);
    v_ops       JSONB;
    v_has_more  BOOLEAN := FALSE;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    v_role := private.playlist_role(p_playlist_id);
    IF v_role IS NULL THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    SELECT head_seq INTO v_head_seq
    FROM public.playlists
    WHERE id = p_playlist_id;

    IF p_since_seq < v_head_seq THEN
        SELECT COALESCE(MIN(seq), v_head_seq + 1) INTO v_min_seq
        FROM public.playlist_oplog
        WHERE playlist_id = p_playlist_id;

        IF p_since_seq > 0 AND (p_since_seq + 1) < v_min_seq THEN
            RETURN jsonb_build_object(
                'status', 'SEQ_EXPIRED',
                'head_seq', v_head_seq::TEXT,
                'min_available_seq', v_min_seq::TEXT
            );
        END IF;
    END IF;

    WITH page AS (
        SELECT seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc, created_at
        FROM public.playlist_oplog
        WHERE playlist_id = p_playlist_id
          AND seq > GREATEST(COALESCE(p_since_seq, 0), 0)
        ORDER BY seq ASC
        LIMIT v_eff_limit + 1
    )
    SELECT
        COALESCE(jsonb_agg(
            jsonb_build_object(
                'seq', seq::TEXT,
                'mutation_id', mutation_id::TEXT,
                'actor_id', actor_id::TEXT,
                'op_kind', op_kind,
                'target_key', target_key,
                'payload', payload,
                'occurred_hlc', occurred_hlc::TEXT,
                'created_at', created_at
            ) ORDER BY seq ASC
        ) FILTER (WHERE rn <= v_eff_limit), '[]'::jsonb),
        COALESCE(BOOL_OR(rn > v_eff_limit), FALSE)
    INTO v_ops, v_has_more
    FROM (
        SELECT *, row_number() OVER (ORDER BY seq ASC) AS rn
        FROM page
    ) numbered;

    RETURN jsonb_build_object(
        'status', 'OK',
        'role', v_role,
        'head_seq', v_head_seq::TEXT,
        'has_more', v_has_more,
        'ops', v_ops
    );
END;
$$;

REVOKE ALL ON FUNCTION public.pull_playlist_delta(UUID, BIGINT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.pull_playlist_delta(UUID, BIGINT, INTEGER) TO authenticated;

CREATE OR REPLACE FUNCTION public.push_playlist_ops(
    p_playlist_id UUID,
    p_device_id   TEXT,
    p_ops         JSONB
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid            UUID := auth.uid();
    v_device_id      TEXT := btrim(COALESCE(p_device_id, ''));
    v_server_now_ms  BIGINT := (EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT;
    v_max_future_ms  CONSTANT BIGINT := 300000;
    v_role           TEXT;
    v_owner_id       UUID;
    v_head_seq       BIGINT;
    v_deleted        BOOLEAN;
    v_op_item        JSONB;
    v_mut_id         UUID;
    v_op_kind        TEXT;
    v_target_key     TEXT;
    v_payload        JSONB;
    v_hlc            BIGINT;
    v_hlc_ms         BIGINT;
    v_expected_epoch BIGINT;
    v_existing_seq   BIGINT;
    v_results        JSONB := '[]'::jsonb;
    v_applied        BOOLEAN;
    v_sort_key       TEXT;
    v_cur_deleted    BOOLEAN;
    v_cur_epoch      BIGINT;
    v_cur_hlc        BIGINT;
    v_cur_by         TEXT;
    v_max_key_len    INTEGER;
    v_rebal_map      JSONB;
    v_rebal_seq      BIGINT;
    v_name           TEXT;
    v_bool           BOOLEAN;
    v_ts             TIMESTAMPTZ;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF char_length(v_device_id) NOT BETWEEN 1 AND 128 THEN
        RETURN jsonb_build_object('status', 'INVALID_DEVICE_ID');
    END IF;

    IF p_ops IS NULL OR jsonb_typeof(p_ops) <> 'array' THEN
        RETURN jsonb_build_object('status', 'INVALID_BATCH');
    END IF;

    IF jsonb_array_length(p_ops) = 0 OR jsonb_array_length(p_ops) > 200 THEN
        RETURN jsonb_build_object('status', 'BATCH_SIZE_INVALID', 'max_batch_size', 200);
    END IF;

    IF octet_length(p_ops::TEXT) > 262144 THEN
        RETURN jsonb_build_object('status', 'PAYLOAD_TOO_LARGE', 'max_bytes', 262144);
    END IF;

    -- Lock exactly one playlist row (O(1) write contention).
    SELECT user_id, head_seq, deleted
    INTO v_owner_id, v_head_seq, v_deleted
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED');
    END IF;

    v_role := private.playlist_role(p_playlist_id);
    IF v_role IS NULL OR v_role = 'public' THEN
        RETURN jsonb_build_object('status', 'ACCESS_REVOKED', 'head_seq', v_head_seq::TEXT);
    END IF;

    FOR v_op_item IN SELECT value FROM jsonb_array_elements(p_ops) LOOP
        v_hlc := public._v5_try_parse_bigint(v_op_item->>'hlc');

        IF (v_op_item->>'mutation_id') IS NULL
           OR (v_op_item->>'mutation_id') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
           OR v_hlc IS NULL
           OR (v_op_item->>'op_kind') NOT IN ('meta_updated', 'playlist_deleted', 'track_added', 'track_moved', 'track_removed')
           OR (v_op_item->'payload') IS NULL
           OR jsonb_typeof(v_op_item->'payload') <> 'object'
        THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', COALESCE(v_op_item->>'mutation_id', ''),
                'status', 'rejected',
                'error_code', 'INVALID_PAYLOAD'
            );
            CONTINUE;
        END IF;

        v_mut_id     := (v_op_item->>'mutation_id')::UUID;
        v_op_kind    := v_op_item->>'op_kind';
        v_target_key := COALESCE(v_op_item->>'target_key', '');
        v_payload    := v_op_item->'payload';
        v_hlc_ms     := (v_hlc >> 22);

        -- Idempotency check
        SELECT seq INTO v_existing_seq
        FROM public.playlist_oplog
        WHERE mutation_id = v_mut_id;

        IF FOUND THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'duplicate',
                'seq', v_existing_seq::TEXT
            );
            CONTINUE;
        END IF;

        -- Clock skew guard (>300s future)
        IF v_hlc <= 0 OR v_hlc_ms > (v_server_now_ms + v_max_future_ms) THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', 'CLOCK_SKEW_EXCESSIVE',
                'server_time_ms', v_server_now_ms::TEXT
            );
            CONTINUE;
        END IF;

        IF v_deleted THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', 'PLAYLIST_DELETED'
            );
            CONTINUE;
        END IF;

        IF v_op_kind IN ('meta_updated', 'playlist_deleted') AND v_role <> 'owner' THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', CASE WHEN v_op_kind = 'meta_updated' THEN 'FORBIDDEN_META' ELSE 'NOT_OWNER' END
            );
            CONTINUE;
        END IF;

        IF v_op_kind IN ('track_added', 'track_moved', 'track_removed') AND v_role NOT IN ('owner', 'editor') THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', 'FORBIDDEN_TRACK'
            );
            CONTINUE;
        END IF;

        v_applied := FALSE;

        IF v_op_kind = 'meta_updated' THEN
            v_name := btrim(COALESCE(v_payload->>'name', ''));
            IF v_payload ? 'name' AND char_length(v_name) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            IF v_payload ? 'is_public' AND v_payload->>'is_public' IS NOT NULL THEN
                v_bool := public._v5_try_parse_boolean(v_payload->>'is_public');
                IF v_bool IS NULL THEN
                    v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                    CONTINUE;
                END IF;
            ELSE
                v_bool := NULL;
            END IF;

            UPDATE public.playlists
            SET name                = CASE WHEN v_payload ? 'name' THEN v_name ELSE name END,
                description         = CASE WHEN v_payload ? 'description' THEN COALESCE(v_payload->>'description', '') ELSE description END,
                cover_url           = CASE WHEN v_payload ? 'cover_url' THEN v_payload->>'cover_url' ELSE cover_url END,
                is_public           = COALESCE(v_bool, is_public),
                youtube_playlist_id = CASE WHEN v_payload ? 'youtube_playlist_id' THEN v_payload->>'youtube_playlist_id' ELSE youtube_playlist_id END,
                modified_hlc        = v_hlc,
                modified_by         = v_device_id,
                updated_at          = now()
            WHERE id = p_playlist_id
              AND (v_hlc, v_device_id) > (modified_hlc, modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (p_playlist_id, v_head_seq, v_mut_id, v_uid, 'meta_updated', p_playlist_id::TEXT, v_payload, v_hlc);
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;

        ELSIF v_op_kind = 'playlist_deleted' THEN
            UPDATE public.playlists
            SET deleted      = TRUE,
                deleted_at   = now(),
                modified_hlc = GREATEST(modified_hlc + 1, v_hlc),
                modified_by  = v_device_id,
                head_seq     = v_head_seq + 1,
                updated_at   = now()
            WHERE id = p_playlist_id;

            v_head_seq := v_head_seq + 1;
            v_deleted  := TRUE;

            INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
            VALUES (p_playlist_id, v_head_seq, v_mut_id, v_uid, 'playlist_deleted', p_playlist_id::TEXT, '{}'::jsonb, v_hlc);

            v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);

        ELSIF v_op_kind = 'track_added' THEN
            IF char_length(v_target_key) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            v_sort_key := COALESCE(v_payload->>'sort_key', 'V');
            IF char_length(v_sort_key) NOT BETWEEN 1 AND 128 OR v_sort_key !~ '^[0-9A-Za-z]+$' THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            v_ts := COALESCE(public._v5_try_parse_timestamptz(v_payload->>'added_at'), now());
            PERFORM public._v5_piggyback_track_meta(v_target_key, v_payload);

            INSERT INTO public.playlist_tracks (
                playlist_id, track_id, user_id, added_by, sort_key, added_at,
                deleted, deleted_at, modified_hlc, modified_by, entry_epoch, updated_at
            ) VALUES (
                p_playlist_id, v_target_key, v_owner_id, v_uid, v_sort_key, v_ts,
                FALSE, NULL, v_hlc, v_device_id, v_head_seq + 1, now()
            )
            ON CONFLICT (playlist_id, track_id) DO UPDATE SET
                added_by     = v_uid,
                sort_key     = EXCLUDED.sort_key,
                added_at     = EXCLUDED.added_at,
                deleted      = FALSE,
                deleted_at   = NULL,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                entry_epoch  = v_head_seq + 1,
                updated_at   = now()
            WHERE (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (playlist_tracks.modified_hlc, playlist_tracks.modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (
                    p_playlist_id, v_head_seq, v_mut_id, v_uid, 'track_added', v_target_key,
                    jsonb_build_object(
                        'sort_key', v_sort_key,
                        'entry_epoch', v_head_seq::TEXT,
                        'added_at', v_ts,
                        'track_title_snapshot', COALESCE(v_payload->>'title', '')
                    ),
                    v_hlc
                );
                v_results := v_results || jsonb_build_object(
                    'mutation_id', v_mut_id::TEXT,
                    'status', 'applied',
                    'seq', v_head_seq::TEXT,
                    'entry_epoch', v_head_seq::TEXT
                );
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;

        ELSIF v_op_kind = 'track_moved' THEN
            v_sort_key := COALESCE(v_payload->>'sort_key', '');
            v_expected_epoch := public._v5_try_parse_bigint(v_op_item->>'expected_entry_epoch');
            IF char_length(v_target_key) NOT BETWEEN 1 AND 256
               OR char_length(v_sort_key) NOT BETWEEN 1 AND 128
               OR v_sort_key !~ '^[0-9A-Za-z]+$'
               OR v_expected_epoch IS NULL
            THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            SELECT deleted, entry_epoch, modified_hlc, modified_by
            INTO v_cur_deleted, v_cur_epoch, v_cur_hlc, v_cur_by
            FROM public.playlist_tracks
            WHERE playlist_id = p_playlist_id AND track_id = v_target_key;

            IF NOT FOUND OR v_cur_deleted OR v_cur_epoch <> v_expected_epoch THEN
                v_results := v_results || jsonb_build_object(
                    'mutation_id', v_mut_id::TEXT,
                    'status', 'stale_move',
                    'error_code', 'STALE_MOVE'
                );
                CONTINUE;
            END IF;

            UPDATE public.playlist_tracks
            SET sort_key     = v_sort_key,
                modified_hlc = v_hlc,
                modified_by  = v_device_id,
                updated_at   = now()
            WHERE playlist_id = p_playlist_id
              AND track_id = v_target_key
              AND NOT deleted
              AND entry_epoch = v_expected_epoch
              AND (v_hlc, v_device_id) > (modified_hlc, modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (
                    p_playlist_id, v_head_seq, v_mut_id, v_uid, 'track_moved', v_target_key,
                    jsonb_build_object('sort_key', v_sort_key, 'entry_epoch', v_expected_epoch::TEXT),
                    v_hlc
                );
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;

        ELSIF v_op_kind = 'track_removed' THEN
            IF char_length(v_target_key) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            UPDATE public.playlist_tracks
            SET deleted      = TRUE,
                deleted_at   = now(),
                modified_hlc = v_hlc,
                modified_by  = v_device_id,
                updated_at   = now()
            WHERE playlist_id = p_playlist_id
              AND track_id = v_target_key
              AND (v_hlc, v_device_id) > (modified_hlc, modified_by)
            RETURNING TRUE INTO v_applied;

            IF COALESCE(v_applied, FALSE) THEN
                v_head_seq := v_head_seq + 1;
                UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
                INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
                VALUES (
                    p_playlist_id, v_head_seq, v_mut_id, v_uid, 'track_removed', v_target_key,
                    jsonb_build_object('track_title_snapshot', COALESCE(v_payload->>'title', '')),
                    v_hlc
                );
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'applied', 'seq', v_head_seq::TEXT);
            ELSE
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'stale');
            END IF;
        END IF;
    END LOOP;

    -- Server-atomic Base62 key rebalance if any active sort_key exceeds 64 chars
    IF NOT v_deleted THEN
        SELECT COALESCE(MAX(char_length(sort_key)), 0)
        INTO v_max_key_len
        FROM public.playlist_tracks
        WHERE playlist_id = p_playlist_id AND NOT deleted;

        IF v_max_key_len > 64 THEN
            v_rebal_map := private._plane_g_rebalance_keys(p_playlist_id);
            v_rebal_seq := v_head_seq + 1;
            v_head_seq  := v_rebal_seq;

            UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
            INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
            VALUES (
                p_playlist_id, v_rebal_seq, NULL, v_uid, 'order_rebalanced', p_playlist_id::TEXT,
                jsonb_build_object('keys', v_rebal_map),
                private._plane_g_server_hlc(p_playlist_id)
            );
        END IF;
    END IF;

    RETURN jsonb_build_object(
        'status', 'OK',
        'head_seq', v_head_seq::TEXT,
        'rebalanced', (v_rebal_seq IS NOT NULL),
        'server_time_ms', v_server_now_ms::TEXT,
        'results', v_results
    );
END;
$$;

REVOKE ALL ON FUNCTION public.push_playlist_ops(UUID, TEXT, JSONB) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.push_playlist_ops(UUID, TEXT, JSONB) TO authenticated;

CREATE OR REPLACE FUNCTION public.create_playlist_invite(
    p_playlist_id UUID,
    p_role        TEXT,
    p_ttl_days    INTEGER DEFAULT 7,
    p_max_uses    INTEGER DEFAULT NULL,
    p_token_hash  TEXT    DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid          UUID := auth.uid();
    v_role         TEXT;
    v_ttl          INTEGER := LEAST(GREATEST(COALESCE(p_ttl_days, 7), 1), 30);
    v_active_links INTEGER;
    v_invite_id    UUID;
    v_expires_at   TIMESTAMPTZ := now() + make_interval(days => v_ttl);
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_role NOT IN ('editor', 'viewer')
       OR COALESCE(char_length(btrim(p_token_hash)), 0) NOT BETWEEN 32 AND 128
       OR (p_max_uses IS NOT NULL AND p_max_uses NOT BETWEEN 1 AND 1000)
    THEN
        RETURN jsonb_build_object('status', 'INVALID_PAYLOAD');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'create_invite', 60) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    PERFORM 1 FROM public.playlists WHERE id = p_playlist_id AND NOT deleted FOR UPDATE;
    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    v_role := private.playlist_role(p_playlist_id);
    IF v_role <> 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    SELECT count(*)::INTEGER INTO v_active_links
    FROM public.playlist_invites
    WHERE playlist_id = p_playlist_id
      AND status = 'pending'
      AND expires_at > now()
      AND (max_uses IS NULL OR used_count < max_uses);

    IF v_active_links >= 10 THEN
        RETURN jsonb_build_object('status', 'ACTIVE_INVITE_LIMIT_REACHED', 'max_active_links', 10);
    END IF;

    INSERT INTO public.playlist_invites (playlist_id, inviter_id, role, token_hash, expires_at, max_uses)
    VALUES (p_playlist_id, v_uid, p_role, btrim(p_token_hash), v_expires_at, p_max_uses)
    RETURNING id INTO v_invite_id;

    PERFORM private._plane_g_recompute_collab(p_playlist_id);

    RETURN jsonb_build_object(
        'status', 'OK',
        'invite_id', v_invite_id::TEXT,
        'expires_at', v_expires_at
    );
END;
$$;

REVOKE ALL ON FUNCTION public.create_playlist_invite(UUID, TEXT, INTEGER, INTEGER, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_playlist_invite(UUID, TEXT, INTEGER, INTEGER, TEXT) TO authenticated;

CREATE OR REPLACE FUNCTION public.preview_playlist_invite(p_token_hash TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid          UUID := auth.uid();
    v_inv          RECORD;
    v_playlist     RECORD;
    v_track_count  INTEGER;
    v_member_role  TEXT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'invite_probe', 30) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    SELECT * INTO v_inv
    FROM public.playlist_invites
    WHERE token_hash = btrim(COALESCE(p_token_hash, ''));

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'INVITE_NOT_FOUND');
    END IF;

    IF v_inv.status = 'revoked' THEN
        RETURN jsonb_build_object('status', 'INVITE_REVOKED');
    END IF;

    IF v_inv.status = 'expired' OR v_inv.expires_at <= now() THEN
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;

    IF v_inv.max_uses IS NOT NULL AND v_inv.used_count >= v_inv.max_uses THEN
        RETURN jsonb_build_object('status', 'INVITE_EXHAUSTED');
    END IF;

    SELECT p.id, p.user_id, p.name, p.cover_url, p.member_count, p.deleted,
           pr.display_name AS owner_display_name, pr.avatar_url AS owner_avatar_url
    INTO v_playlist
    FROM public.playlists p
    LEFT JOIN public.profiles pr ON pr.id = p.user_id
    WHERE p.id = v_inv.playlist_id;

    IF NOT FOUND OR v_playlist.deleted THEN
        RETURN jsonb_build_object('status', 'PLAYLIST_DELETED');
    END IF;

    v_member_role := private.playlist_role(v_inv.playlist_id);
    IF v_member_role IN ('owner', 'editor', 'viewer') THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER', 'playlist_id', v_playlist.id::TEXT, 'role', v_member_role);
    END IF;

    SELECT count(*)::INTEGER INTO v_track_count
    FROM public.playlist_tracks
    WHERE playlist_id = v_inv.playlist_id AND NOT deleted;

    -- Sanitized 8-field preview card only; zero tracklist or collaborator list disclosure.
    RETURN jsonb_build_object(
        'status', 'OK',
        'playlist_id', v_playlist.id::TEXT,
        'preview', jsonb_build_object(
            'playlist_name', v_playlist.name,
            'cover_url', v_playlist.cover_url,
            'owner_display_name', COALESCE(v_playlist.owner_display_name, ''),
            'owner_avatar_url', v_playlist.owner_avatar_url,
            'track_count', v_track_count,
            'member_count', v_playlist.member_count,
            'granted_role', v_inv.role,
            'expires_at', v_inv.expires_at
        )
    );
END;
$$;

REVOKE ALL ON FUNCTION public.preview_playlist_invite(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.preview_playlist_invite(TEXT) TO authenticated;

CREATE OR REPLACE FUNCTION public.accept_playlist_invite(p_token_hash TEXT)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_inv         RECORD;
    v_playlist    RECORD;
    v_head_seq    BIGINT;
    v_active_cnt  INTEGER;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'invite_probe', 30) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    SELECT * INTO v_inv
    FROM public.playlist_invites
    WHERE token_hash = btrim(COALESCE(p_token_hash, ''))
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'INVITE_NOT_FOUND');
    END IF;

    IF v_inv.status = 'revoked' THEN
        RETURN jsonb_build_object('status', 'INVITE_REVOKED');
    END IF;

    IF v_inv.status = 'expired' OR v_inv.expires_at <= now() THEN
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;

    IF v_inv.max_uses IS NOT NULL AND v_inv.used_count >= v_inv.max_uses THEN
        RETURN jsonb_build_object('status', 'INVITE_EXHAUSTED');
    END IF;

    SELECT id, user_id, head_seq, deleted
    INTO v_playlist
    FROM public.playlists
    WHERE id = v_inv.playlist_id
    FOR UPDATE;

    IF NOT FOUND OR v_playlist.deleted THEN
        RETURN jsonb_build_object('status', 'PLAYLIST_DELETED');
    END IF;

    IF v_playlist.user_id = v_uid THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER', 'playlist_id', v_playlist.id::TEXT, 'role', 'owner');
    END IF;

    IF EXISTS (
        SELECT 1 FROM public.playlist_members
        WHERE playlist_id = v_inv.playlist_id AND user_id = v_uid AND removed_at IS NULL
    ) THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER', 'playlist_id', v_playlist.id::TEXT);
    END IF;

    SELECT count(*)::INTEGER INTO v_active_cnt
    FROM public.playlist_members
    WHERE playlist_id = v_inv.playlist_id AND removed_at IS NULL;

    IF (1 + v_active_cnt) >= 1000 THEN
        RETURN jsonb_build_object('status', 'COLLABORATOR_CAP_REACHED', 'max_members', 1000);
    END IF;

    v_head_seq := v_playlist.head_seq + 1;

    INSERT INTO public.playlist_members (playlist_id, user_id, role, added_by, joined_at, removed_at, updated_seq)
    VALUES (v_inv.playlist_id, v_uid, v_inv.role, v_inv.inviter_id, now(), NULL, v_head_seq)
    ON CONFLICT (playlist_id, user_id) DO UPDATE SET
        role        = EXCLUDED.role,
        added_by    = EXCLUDED.added_by,
        joined_at   = now(),
        removed_at  = NULL,
        updated_seq = v_head_seq;

    UPDATE public.playlist_invites
    SET used_count = used_count + 1,
        status     = CASE WHEN max_uses IS NOT NULL AND (used_count + 1) >= max_uses THEN 'accepted' ELSE status END
    WHERE id = v_inv.id;

    UPDATE public.playlists SET head_seq = v_head_seq WHERE id = v_inv.playlist_id;
    PERFORM private._plane_g_recompute_collab(v_inv.playlist_id);

    INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
    VALUES (
        v_inv.playlist_id, v_head_seq, NULL, v_uid, 'member_joined', v_uid::TEXT,
        jsonb_build_object('role', v_inv.role, 'invite_id', v_inv.id::TEXT),
        private._plane_g_server_hlc(v_inv.playlist_id)
    );

    RETURN jsonb_build_object(
        'status', 'OK',
        'playlist_id', v_inv.playlist_id::TEXT,
        'role', v_inv.role,
        'head_seq', v_head_seq::TEXT
    );
END;
$$;

REVOKE ALL ON FUNCTION public.accept_playlist_invite(TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_playlist_invite(TEXT) TO authenticated;

CREATE OR REPLACE FUNCTION public.revoke_playlist_invite(p_invite_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid         UUID := auth.uid();
    v_playlist_id UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT playlist_id INTO v_playlist_id
    FROM public.playlist_invites
    WHERE id = p_invite_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF private.playlist_role(v_playlist_id) <> 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    UPDATE public.playlist_invites
    SET status = 'revoked'
    WHERE id = p_invite_id AND status = 'pending';

    PERFORM private._plane_g_recompute_collab(v_playlist_id);

    RETURN jsonb_build_object('status', 'OK', 'invite_id', p_invite_id::TEXT);
END;
$$;

REVOKE ALL ON FUNCTION public.revoke_playlist_invite(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.revoke_playlist_invite(UUID) TO authenticated;

CREATE OR REPLACE FUNCTION public.set_member_role(
    p_playlist_id    UUID,
    p_target_user_id UUID,
    p_role           TEXT
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid      UUID := auth.uid();
    v_head_seq BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_role NOT IN ('editor', 'viewer') THEN
        RETURN jsonb_build_object('status', 'INVALID_PAYLOAD');
    END IF;

    SELECT head_seq INTO v_head_seq
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF private.playlist_role(p_playlist_id) <> 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    v_head_seq := v_head_seq + 1;

    UPDATE public.playlist_members
    SET role        = p_role,
        updated_seq = v_head_seq
    WHERE playlist_id = p_playlist_id
      AND user_id = p_target_user_id
      AND removed_at IS NULL;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'MEMBER_NOT_FOUND');
    END IF;

    UPDATE public.playlists SET head_seq = v_head_seq, updated_at = now() WHERE id = p_playlist_id;
    INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
    VALUES (
        p_playlist_id, v_head_seq, NULL, v_uid, 'member_role_changed', p_target_user_id::TEXT,
        jsonb_build_object('role', p_role),
        private._plane_g_server_hlc(p_playlist_id)
    );

    RETURN jsonb_build_object('status', 'OK', 'head_seq', v_head_seq::TEXT);
END;
$$;

REVOKE ALL ON FUNCTION public.set_member_role(UUID, UUID, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.set_member_role(UUID, UUID, TEXT) TO authenticated;

CREATE OR REPLACE FUNCTION public.remove_member(
    p_playlist_id    UUID,
    p_target_user_id UUID,
    p_remove_tracks  BOOLEAN DEFAULT FALSE
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid            UUID := auth.uid();
    v_head_seq       BIGINT;
    v_hlc            BIGINT;
    v_removed_tracks INTEGER := 0;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT head_seq INTO v_head_seq
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF private.playlist_role(p_playlist_id) <> 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    v_head_seq := v_head_seq + 1;
    v_hlc      := private._plane_g_server_hlc(p_playlist_id);

    UPDATE public.playlist_members
    SET removed_at  = now(),
        updated_seq = v_head_seq
    WHERE playlist_id = p_playlist_id
      AND user_id = p_target_user_id
      AND removed_at IS NULL;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'MEMBER_NOT_FOUND');
    END IF;

    INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
    VALUES (
        p_playlist_id, v_head_seq, NULL, v_uid, 'member_removed', p_target_user_id::TEXT,
        jsonb_build_object('remove_tracks', COALESCE(p_remove_tracks, FALSE)),
        v_hlc
    );

    IF COALESCE(p_remove_tracks, FALSE) THEN
        UPDATE public.playlist_tracks
        SET deleted      = TRUE,
            deleted_at   = now(),
            modified_hlc = v_hlc,
            modified_by  = 'server',
            updated_at   = now()
        WHERE playlist_id = p_playlist_id
          AND added_by = p_target_user_id
          AND NOT deleted;

        GET DIAGNOSTICS v_removed_tracks = ROW_COUNT;

        IF v_removed_tracks > 0 THEN
            v_head_seq := v_head_seq + 1;
            INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
            VALUES (
                p_playlist_id, v_head_seq, NULL, v_uid, 'member_tracks_removed', p_target_user_id::TEXT,
                jsonb_build_object('removed_count', v_removed_tracks),
                v_hlc
            );
        END IF;
    END IF;

    UPDATE public.playlists SET head_seq = v_head_seq WHERE id = p_playlist_id;
    PERFORM private._plane_g_recompute_collab(p_playlist_id);

    RETURN jsonb_build_object(
        'status', 'OK',
        'head_seq', v_head_seq::TEXT,
        'removed_tracks', v_removed_tracks
    );
END;
$$;

REVOKE ALL ON FUNCTION public.remove_member(UUID, UUID, BOOLEAN) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.remove_member(UUID, UUID, BOOLEAN) TO authenticated;

CREATE OR REPLACE FUNCTION public.leave_playlist(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid      UUID := auth.uid();
    v_owner_id UUID;
    v_head_seq BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT user_id, head_seq INTO v_owner_id, v_head_seq
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF v_owner_id = v_uid THEN
        RETURN jsonb_build_object('status', 'OWNER_CANNOT_LEAVE');
    END IF;

    v_head_seq := v_head_seq + 1;

    UPDATE public.playlist_members
    SET removed_at  = now(),
        updated_seq = v_head_seq
    WHERE playlist_id = p_playlist_id
      AND user_id = v_uid
      AND removed_at IS NULL;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_A_MEMBER');
    END IF;

    UPDATE public.playlists SET head_seq = v_head_seq WHERE id = p_playlist_id;
    PERFORM private._plane_g_recompute_collab(p_playlist_id);

    INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
    VALUES (
        p_playlist_id, v_head_seq, NULL, v_uid, 'member_left', v_uid::TEXT, '{}'::jsonb,
        private._plane_g_server_hlc(p_playlist_id)
    );

    RETURN jsonb_build_object('status', 'OK', 'head_seq', v_head_seq::TEXT);
END;
$$;

REVOKE ALL ON FUNCTION public.leave_playlist(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.leave_playlist(UUID) TO authenticated;

CREATE OR REPLACE FUNCTION public.restore_playlist(p_playlist_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_playlist   RECORD;
    v_head_seq   BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT user_id, head_seq, deleted, deleted_at
    INTO v_playlist
    FROM public.playlists
    WHERE id = p_playlist_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF v_playlist.user_id <> v_uid THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    IF NOT v_playlist.deleted THEN
        RETURN jsonb_build_object('status', 'OK', 'head_seq', v_playlist.head_seq::TEXT);
    END IF;

    IF v_playlist.deleted_at IS NOT NULL AND v_playlist.deleted_at < now() - INTERVAL '30 days' THEN
        RETURN jsonb_build_object('status', 'TRASH_EXPIRED');
    END IF;

    v_head_seq := v_playlist.head_seq + 1;

    UPDATE public.playlists
    SET deleted      = FALSE,
        deleted_at   = NULL,
        head_seq     = v_head_seq,
        modified_hlc = private._plane_g_server_hlc(p_playlist_id),
        modified_by  = 'server',
        updated_at   = now()
    WHERE id = p_playlist_id;

    INSERT INTO public.playlist_oplog (playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc)
    VALUES (
        p_playlist_id, v_head_seq, NULL, v_uid, 'playlist_restored', p_playlist_id::TEXT, '{}'::jsonb,
        private._plane_g_server_hlc(p_playlist_id)
    );

    RETURN jsonb_build_object('status', 'OK', 'head_seq', v_head_seq::TEXT);
END;
$$;

REVOKE ALL ON FUNCTION public.restore_playlist(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.restore_playlist(UUID) TO authenticated;

-- 9. Fence legacy sync_push_v5 off collaborative playlists (UPGRADE_REQUIRED)
--    and keep head_seq / entry_epoch accurate for non-collaborative playlists.
CREATE OR REPLACE FUNCTION public._plane_g_guard_legacy_playlist_write()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    IF TG_TABLE_NAME = 'playlists' THEN
        IF OLD.is_collaborative AND current_setting('streamify.plane_g_active', TRUE) IS DISTINCT FROM 'true' THEN
            RAISE EXCEPTION 'UPGRADE_REQUIRED: collaborative playlists require Plane G'
                USING ERRCODE = 'P0001';
        END IF;
    ELSIF TG_TABLE_NAME = 'playlist_tracks' THEN
        IF EXISTS (
            SELECT 1 FROM public.playlists p
            WHERE p.id = NEW.playlist_id AND p.is_collaborative
        ) AND current_setting('streamify.plane_g_active', TRUE) IS DISTINCT FROM 'true' THEN
            RAISE EXCEPTION 'UPGRADE_REQUIRED: collaborative playlists require Plane G'
                USING ERRCODE = 'P0001';
        END IF;
    END IF;
    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION public._plane_g_guard_legacy_playlist_write() FROM PUBLIC, anon, authenticated;

-- Update sync_push_v5 playlist & playlist_track branches to return UPGRADE_REQUIRED
-- cleanly in the JSON envelope (never relying on SQL exceptions for business errors).
DO $$
DECLARE
    v_def TEXT;
    v_old_pl TEXT := $s$v_entity_key := v_playlist_id::TEXT;$s$;
    v_new_pl TEXT := $s$v_entity_key := v_playlist_id::TEXT;
            IF EXISTS (SELECT 1 FROM public.playlists WHERE id = v_playlist_id AND is_collaborative) THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'UPGRADE_REQUIRED');
                CONTINUE;
            END IF;$s$;
    v_old_pt TEXT := $s$SELECT deleted INTO v_parent_deleted
            FROM public.playlists
            WHERE id = v_playlist_id AND user_id = v_user_id;$s$;
    v_new_pt TEXT := $s$IF EXISTS (SELECT 1 FROM public.playlists WHERE id = v_playlist_id AND is_collaborative) THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'UPGRADE_REQUIRED');
                CONTINUE;
            END IF;

            SELECT deleted INTO v_parent_deleted
            FROM public.playlists
            WHERE id = v_playlist_id AND user_id = v_user_id;$s$;
BEGIN
    SELECT pg_get_functiondef('public.sync_push_v5(text, jsonb)'::regprocedure) INTO v_def;
    IF position('UPGRADE_REQUIRED' IN v_def) = 0 THEN
        v_def := replace(v_def, v_old_pl, v_new_pl);
        v_def := replace(v_def, v_old_pt, v_new_pt);
        EXECUTE v_def;
    END IF;
END $$;
