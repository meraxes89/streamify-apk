-- ============================================================================
-- Plane G Phase 3 Fast-Follows:
--   1. Realtime Doorbell (realtime.messages RLS + head_seq broadcast trigger)
--   2. Paged Activity History RPC (pull_playlist_activity)
--   3. Targeted People-Search & Pending Invite Inbox RPCs
--   4. 30-Day Trash Listing & Playlist Reporting RPCs
-- ============================================================================

-- 1. Realtime Doorbell: content-free {playlist_id, head_seq} broadcast on head_seq advance
-- Guarded for vanilla Postgres CI replay where Supabase's realtime schema is absent.
DO $$
BEGIN
    IF to_regclass('realtime.messages') IS NOT NULL THEN
        EXECUTE 'DROP POLICY IF EXISTS "playlist_collab_realtime_select" ON realtime.messages';
        EXECUTE $policy$
            CREATE POLICY "playlist_collab_realtime_select"
                ON realtime.messages
                FOR SELECT
                TO authenticated
                USING (
                    realtime.topic() ~ '^playlist:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'
                    AND private.playlist_role(substring(realtime.topic() FROM 10)::UUID) IS NOT NULL
                )
        $policy$;
    END IF;
END;
$$;

CREATE OR REPLACE FUNCTION public._plane_g_broadcast_head_seq()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    IF COALESCE(NEW.is_collaborative, FALSE)
       AND COALESCE(NEW.deleted, FALSE) = FALSE
       AND NEW.head_seq IS DISTINCT FROM OLD.head_seq
       AND NEW.head_seq > COALESCE(OLD.head_seq, 0) THEN
        BEGIN
            PERFORM realtime.send(
                jsonb_build_object(
                    'playlist_id', NEW.id::TEXT,
                    'head_seq', NEW.head_seq::TEXT
                ),
                'head_seq',
                'playlist:' || NEW.id::TEXT,
                TRUE
            );
        EXCEPTION WHEN OTHERS THEN
            -- Best-effort doorbell: never abort collaborative writes on Realtime errors
            NULL;
        END;
    END IF;
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS tg_plane_g_broadcast_head_seq ON public.playlists;
CREATE TRIGGER tg_plane_g_broadcast_head_seq
    AFTER UPDATE OF head_seq ON public.playlists
    FOR EACH ROW
    EXECUTE FUNCTION public._plane_g_broadcast_head_seq();

-- 2. Paged Activity History RPC (read-only over playlist_oplog)
CREATE OR REPLACE FUNCTION public.pull_playlist_activity(
    p_playlist_id UUID,
    p_before_seq  BIGINT DEFAULT NULL,
    p_limit       INTEGER DEFAULT 50
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid            UUID := auth.uid();
    v_limit          INTEGER := LEAST(GREATEST(COALESCE(p_limit, 50), 1), 100);
    v_entries        JSONB := '[]'::jsonb;
    v_has_more       BOOLEAN := FALSE;
    v_next_before    BIGINT := NULL;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF private.playlist_role(p_playlist_id) IS NULL THEN
        RETURN jsonb_build_object('status', 'FORBIDDEN');
    END IF;

    WITH raw_rows AS (
        SELECT
            o.seq,
            o.actor_id,
            p.display_name AS actor_name,
            p.avatar_url   AS actor_avatar_url,
            o.op_kind,
            o.target_key,
            o.payload,
            o.occurred_hlc
        FROM public.playlist_oplog o
        LEFT JOIN public.profiles p ON p.id = o.actor_id
        WHERE o.playlist_id = p_playlist_id
          AND (p_before_seq IS NULL OR o.seq < p_before_seq)
        ORDER BY o.seq DESC
        LIMIT v_limit + 1
    ),
    bounded AS (
        SELECT * FROM raw_rows ORDER BY seq DESC LIMIT v_limit
    )
    SELECT
        COALESCE(
            jsonb_agg(
                jsonb_build_object(
                    'seq',              b.seq::TEXT,
                    'actor_id',         b.actor_id::TEXT,
                    'actor_name',       b.actor_name,
                    'actor_avatar_url', b.actor_avatar_url,
                    'op_kind',          b.op_kind,
                    'target_key',       b.target_key,
                    'payload',          b.payload,
                    'occurred_hlc',     b.occurred_hlc::TEXT
                )
                ORDER BY b.seq DESC
            ),
            '[]'::jsonb
        ),
        (SELECT COUNT(*) > v_limit FROM raw_rows),
        (SELECT MIN(b2.seq) FROM bounded b2)
    INTO v_entries, v_has_more, v_next_before
    FROM bounded b;

    RETURN jsonb_build_object(
        'status',          'OK',
        'entries',         v_entries,
        'has_more',        COALESCE(v_has_more, FALSE),
        'next_before_seq', CASE WHEN v_has_more AND v_next_before IS NOT NULL THEN v_next_before::TEXT ELSE NULL END
    );
END;
$$;

REVOKE ALL ON FUNCTION public.pull_playlist_activity(UUID, BIGINT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.pull_playlist_activity(UUID, BIGINT, INTEGER) TO authenticated;

-- 3. Targeted People-Search & Pending Invite Inbox RPCs
CREATE OR REPLACE FUNCTION public.search_collaborator_candidates(
    p_playlist_id UUID,
    p_query       TEXT,
    p_limit       INTEGER DEFAULT 15
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_query      TEXT := btrim(COALESCE(p_query, ''));
    v_escaped    TEXT;
    v_limit      INTEGER := LEAST(GREATEST(COALESCE(p_limit, 15), 1), 20);
    v_candidates JSONB := '[]'::jsonb;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF private.playlist_role(p_playlist_id) IS DISTINCT FROM 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    IF char_length(v_query) < 2 THEN
        RETURN jsonb_build_object('status', 'OK', 'candidates', '[]'::jsonb);
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'search_candidates', 60) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    v_escaped := replace(replace(replace(v_query, '\', '\\'), '%', '\%'), '_', '\_');

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'user_id',      c.id::TEXT,
                'display_name', c.display_name,
                'avatar_url',   c.avatar_url
            )
            ORDER BY c.display_name ASC
        ),
        '[]'::jsonb
    )
    INTO v_candidates
    FROM (
        SELECT p.id, p.display_name, p.avatar_url
        FROM public.profiles p
        WHERE p.id <> v_uid
          AND COALESCE(p.is_private, FALSE) = FALSE
          AND p.display_name IS NOT NULL
          AND p.display_name ILIKE ('%' || v_escaped || '%') ESCAPE '\'
          AND NOT EXISTS (
              SELECT 1 FROM public.playlist_members m
              WHERE m.playlist_id = p_playlist_id AND m.user_id = p.id
          )
          AND NOT EXISTS (
              SELECT 1 FROM public.playlist_invites i
              WHERE i.playlist_id = p_playlist_id
                AND i.invitee_user_id = p.id
                AND i.status = 'pending'
                AND i.expires_at > now()
          )
        ORDER BY p.display_name ASC
        LIMIT v_limit
    ) c;

    RETURN jsonb_build_object('status', 'OK', 'candidates', v_candidates);
END;
$$;

REVOKE ALL ON FUNCTION public.search_collaborator_candidates(UUID, TEXT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.search_collaborator_candidates(UUID, TEXT, INTEGER) TO authenticated;

CREATE OR REPLACE FUNCTION public.create_targeted_playlist_invite(
    p_playlist_id     UUID,
    p_invitee_user_id UUID,
    p_role            TEXT DEFAULT 'editor',
    p_expires_in_days INTEGER DEFAULT 7
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_days       INTEGER := LEAST(GREATEST(COALESCE(p_expires_in_days, 7), 1), 30);
    v_expires_at TIMESTAMPTZ := now() + make_interval(days => v_days);
    v_token_hash TEXT;
    v_invite_id  UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF private.playlist_role(p_playlist_id) IS DISTINCT FROM 'owner' THEN
        RETURN jsonb_build_object('status', 'NOT_OWNER');
    END IF;

    IF p_role NOT IN ('editor', 'viewer') THEN
        RETURN jsonb_build_object('status', 'INVALID_ROLE');
    END IF;

    IF p_invitee_user_id IS NULL OR p_invitee_user_id = v_uid THEN
        RETURN jsonb_build_object('status', 'CANNOT_INVITE_SELF');
    END IF;

    IF NOT EXISTS (SELECT 1 FROM public.profiles WHERE id = p_invitee_user_id) THEN
        RETURN jsonb_build_object('status', 'USER_NOT_FOUND');
    END IF;

    IF EXISTS (
        SELECT 1 FROM public.playlist_members
        WHERE playlist_id = p_playlist_id AND user_id = p_invitee_user_id
    ) THEN
        RETURN jsonb_build_object('status', 'ALREADY_MEMBER');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'create_invite', 30) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    v_token_hash := replace(gen_random_uuid()::TEXT, '-', '') || replace(gen_random_uuid()::TEXT, '-', '');

    BEGIN
        INSERT INTO public.playlist_invites (
            playlist_id, inviter_id, invitee_user_id, role, token_hash, status, expires_at, max_uses
        )
        VALUES (
            p_playlist_id, v_uid, p_invitee_user_id, p_role, v_token_hash, 'pending', v_expires_at, 1
        )
        RETURNING id INTO v_invite_id;
    EXCEPTION WHEN unique_violation THEN
        RETURN jsonb_build_object('status', 'ALREADY_INVITED');
    END;

    RETURN jsonb_build_object(
        'status',     'OK',
        'invite_id',  v_invite_id::TEXT,
        'expires_at', v_expires_at
    );
END;
$$;

REVOKE ALL ON FUNCTION public.create_targeted_playlist_invite(UUID, UUID, TEXT, INTEGER) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.create_targeted_playlist_invite(UUID, UUID, TEXT, INTEGER) TO authenticated;

CREATE OR REPLACE FUNCTION public.get_my_playlist_invites()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid     UUID := auth.uid();
    v_invites JSONB := '[]'::jsonb;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'invite_id',          i.id::TEXT,
                'playlist_id',        pl.id::TEXT,
                'playlist_title',     pl.name,
                'playlist_cover_url', pl.cover_url,
                'track_count',        (
                    SELECT COUNT(*)::INTEGER
                    FROM public.playlist_tracks pt
                    WHERE pt.playlist_id = pl.id AND COALESCE(pt.deleted, FALSE) = FALSE
                ),
                'role',               i.role,
                'inviter_id',         i.inviter_id::TEXT,
                'inviter_name',       inv.display_name,
                'inviter_avatar_url', inv.avatar_url,
                'expires_at',         i.expires_at,
                'created_at',         i.created_at
            )
            ORDER BY i.created_at DESC
        ),
        '[]'::jsonb
    )
    INTO v_invites
    FROM public.playlist_invites i
    JOIN public.playlists pl ON pl.id = i.playlist_id
    LEFT JOIN public.profiles inv ON inv.id = i.inviter_id
    WHERE i.invitee_user_id = v_uid
      AND i.status = 'pending'
      AND i.expires_at > now()
      AND COALESCE(pl.deleted, FALSE) = FALSE;

    RETURN jsonb_build_object('status', 'OK', 'invites', v_invites);
END;
$$;

REVOKE ALL ON FUNCTION public.get_my_playlist_invites() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_my_playlist_invites() TO authenticated;

CREATE OR REPLACE FUNCTION public.accept_targeted_playlist_invite(p_invite_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid        UUID := auth.uid();
    v_invite     RECORD;
    v_playlist   RECORD;
    v_head_seq   BIGINT;
    v_hlc        BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT * INTO v_invite
    FROM public.playlist_invites
    WHERE id = p_invite_id
    FOR UPDATE;

    IF NOT FOUND THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF v_invite.invitee_user_id IS DISTINCT FROM v_uid THEN
        RETURN jsonb_build_object('status', 'FORBIDDEN');
    END IF;

    IF v_invite.status <> 'pending' THEN
        RETURN jsonb_build_object('status', 'INVITE_NOT_PENDING');
    END IF;

    IF v_invite.expires_at <= now() THEN
        UPDATE public.playlist_invites SET status = 'expired' WHERE id = p_invite_id;
        RETURN jsonb_build_object('status', 'INVITE_EXPIRED');
    END IF;

    SELECT id, head_seq, deleted
    INTO v_playlist
    FROM public.playlists
    WHERE id = v_invite.playlist_id
    FOR UPDATE;

    IF NOT FOUND OR COALESCE(v_playlist.deleted, FALSE) THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    INSERT INTO public.playlist_members (playlist_id, user_id, role, added_by)
    VALUES (v_invite.playlist_id, v_uid, v_invite.role, v_invite.inviter_id)
    ON CONFLICT (playlist_id, user_id) DO NOTHING;

    UPDATE public.playlist_invites
    SET status     = 'accepted',
        used_count = used_count + 1
    WHERE id = p_invite_id;

    PERFORM private._plane_g_recompute_collab(v_invite.playlist_id);

    v_head_seq := v_playlist.head_seq + 1;
    v_hlc := private._plane_g_server_hlc(v_invite.playlist_id);

    UPDATE public.playlists
    SET head_seq     = v_head_seq,
        modified_hlc = v_hlc,
        modified_by  = 'server',
        updated_at   = now()
    WHERE id = v_invite.playlist_id;

    INSERT INTO public.playlist_oplog (
        playlist_id, seq, mutation_id, actor_id, op_kind, target_key, payload, occurred_hlc
    )
    VALUES (
        v_invite.playlist_id, v_head_seq, NULL, v_uid, 'member_joined', v_uid::TEXT,
        jsonb_build_object('role', v_invite.role, 'via', 'targeted_invite'), v_hlc
    );

    RETURN jsonb_build_object(
        'status',      'OK',
        'playlist_id', v_invite.playlist_id::TEXT,
        'role',        v_invite.role,
        'head_seq',    v_head_seq::TEXT
    );
END;
$$;

REVOKE ALL ON FUNCTION public.accept_targeted_playlist_invite(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_targeted_playlist_invite(UUID) TO authenticated;

CREATE OR REPLACE FUNCTION public.decline_playlist_invite(p_invite_id UUID)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid UUID := auth.uid();
    v_updated UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    UPDATE public.playlist_invites
    SET status = 'declined'
    WHERE id = p_invite_id
      AND invitee_user_id = v_uid
      AND status = 'pending'
    RETURNING id INTO v_updated;

    IF v_updated IS NULL THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    RETURN jsonb_build_object('status', 'OK');
END;
$$;

REVOKE ALL ON FUNCTION public.decline_playlist_invite(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.decline_playlist_invite(UUID) TO authenticated;

-- 4. 30-Day Trash Listing & Playlist Reporting RPCs
CREATE OR REPLACE FUNCTION public.get_deleted_collaborative_playlists()
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid       UUID := auth.uid();
    v_playlists JSONB := '[]'::jsonb;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'playlist_id',  pl.id::TEXT,
                'title',        pl.name,
                'cover_url',    pl.cover_url,
                'member_count', pl.member_count,
                'track_count',  (
                    SELECT COUNT(*)::INTEGER
                    FROM public.playlist_tracks pt
                    WHERE pt.playlist_id = pl.id AND COALESCE(pt.deleted, FALSE) = FALSE
                ),
                'deleted_at',   pl.deleted_at,
                'expires_at',   pl.deleted_at + INTERVAL '30 days'
            )
            ORDER BY pl.deleted_at DESC
        ),
        '[]'::jsonb
    )
    INTO v_playlists
    FROM public.playlists pl
    WHERE pl.user_id = v_uid
      AND COALESCE(pl.deleted, FALSE) = TRUE
      AND pl.deleted_at IS NOT NULL
      AND pl.deleted_at >= now() - INTERVAL '30 days';

    RETURN jsonb_build_object('status', 'OK', 'playlists', v_playlists);
END;
$$;

REVOKE ALL ON FUNCTION public.get_deleted_collaborative_playlists() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_deleted_collaborative_playlists() TO authenticated;

CREATE OR REPLACE FUNCTION public.report_playlist(
    p_playlist_id UUID,
    p_reason      TEXT,
    p_details     TEXT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, private, pg_temp
AS $$
DECLARE
    v_uid       UUID := auth.uid();
    v_report_id UUID;
BEGIN
    IF v_uid IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_reason NOT IN ('spam', 'abuse', 'inappropriate', 'copyright', 'other') THEN
        RETURN jsonb_build_object('status', 'INVALID_REASON');
    END IF;

    IF NOT EXISTS (SELECT 1 FROM public.playlists WHERE id = p_playlist_id) THEN
        RETURN jsonb_build_object('status', 'NOT_FOUND');
    END IF;

    IF NOT private._plane_g_check_rate_limit(v_uid, 'report_playlist', 10) THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED');
    END IF;

    INSERT INTO public.playlist_reports (playlist_id, reporter_id, reason, details)
    VALUES (
        p_playlist_id,
        v_uid,
        p_reason,
        NULLIF(left(btrim(COALESCE(p_details, '')), 500), '')
    )
    RETURNING id INTO v_report_id;

    RETURN jsonb_build_object('status', 'OK', 'report_id', v_report_id::TEXT);
END;
$$;

REVOKE ALL ON FUNCTION public.report_playlist(UUID, TEXT, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.report_playlist(UUID, TEXT, TEXT) TO authenticated;
