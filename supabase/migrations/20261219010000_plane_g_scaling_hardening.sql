-- Plane G & S11 Server Scaling Hardening (P1-1, P1-2, P1-9):
-- 1. P1-1: Statement-level coalescing for tg_plane_g_broadcast_head_seq so multi-row
--    updates emit at most one realtime.send() broadcast per playlist per statement.
-- 2. P1-2: Statement-level coalescing for tg_user_listening_daily_bump_rev so batch
--    inserts/updates bump user_sync_state.activity_head_rev once per user per statement
--    instead of serializing N row-lock acquisitions.
-- 3. P1-9: Replace N+1 correlated COUNT(*) subqueries in get_my_playlist_invites()
--    and get_deleted_collaborative_playlists() with a single grouped CTE + LEFT JOIN.
--
-- Security posture preserved: every SECURITY DEFINER function keeps pinned search_path,
-- internal trigger helpers stay revoked from PUBLIC/anon/authenticated, and RPC grants
-- match prior definitions.

BEGIN;

-- ============================================================================
-- 1. P1-1: Statement-level Plane G head_seq broadcast coalescing
-- ============================================================================

DROP TRIGGER IF EXISTS tg_plane_g_broadcast_head_seq ON public.playlists;

CREATE OR REPLACE FUNCTION public._plane_g_broadcast_head_seq()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_row RECORD;
BEGIN
    FOR v_row IN
        SELECT n.id AS playlist_id, MAX(n.head_seq) AS head_seq
        FROM new_rows n
        JOIN old_rows o ON o.id = n.id
        WHERE COALESCE(n.is_collaborative, FALSE)
          AND COALESCE(n.deleted, FALSE) = FALSE
          AND n.head_seq IS DISTINCT FROM o.head_seq
          AND n.head_seq > COALESCE(o.head_seq, 0)
        GROUP BY n.id
    LOOP
        BEGIN
            PERFORM realtime.send(
                jsonb_build_object(
                    'playlist_id', v_row.playlist_id::TEXT,
                    'head_seq', v_row.head_seq::TEXT
                ),
                'head_seq',
                'playlist:' || v_row.playlist_id::TEXT,
                TRUE
            );
        EXCEPTION WHEN OTHERS THEN
            -- Best-effort doorbell: never abort collaborative writes on Realtime errors.
            NULL;
        END;
    END LOOP;
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION public._plane_g_broadcast_head_seq() FROM PUBLIC, anon, authenticated;

CREATE TRIGGER tg_plane_g_broadcast_head_seq
    AFTER UPDATE ON public.playlists
    REFERENCING OLD TABLE AS old_rows NEW TABLE AS new_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION public._plane_g_broadcast_head_seq();

-- ============================================================================
-- 2. P1-2: Statement-level activity_head_rev bump on user_listening_daily
-- ============================================================================

DROP TRIGGER IF EXISTS tg_user_listening_daily_bump_rev ON public.user_listening_daily;
DROP TRIGGER IF EXISTS tg_user_listening_daily_bump_rev_ins ON public.user_listening_daily;
DROP TRIGGER IF EXISTS tg_user_listening_daily_bump_rev_upd ON public.user_listening_daily;

CREATE OR REPLACE FUNCTION public._tg_bump_activity_head_rev()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    INSERT INTO public.user_sync_state (user_id, head_rev, min_available_rev, activity_head_rev, updated_at)
    SELECT DISTINCT nr.user_id, 0, 0, 1, now()
    FROM new_rows nr
    WHERE nr.user_id IS NOT NULL
    ON CONFLICT (user_id) DO UPDATE
    SET activity_head_rev = public.user_sync_state.activity_head_rev + 1,
        updated_at = now();
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION public._tg_bump_activity_head_rev() FROM PUBLIC, anon, authenticated;

CREATE TRIGGER tg_user_listening_daily_bump_rev_ins
    AFTER INSERT ON public.user_listening_daily
    REFERENCING NEW TABLE AS new_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION public._tg_bump_activity_head_rev();

CREATE TRIGGER tg_user_listening_daily_bump_rev_upd
    AFTER UPDATE ON public.user_listening_daily
    REFERENCING NEW TABLE AS new_rows
    FOR EACH STATEMENT
    EXECUTE FUNCTION public._tg_bump_activity_head_rev();

-- ============================================================================
-- 3. P1-9: Set-based track_count CTEs in invite & trash RPCs
-- ============================================================================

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

    WITH visible_invites AS (
        SELECT
            i.id,
            i.playlist_id,
            i.role,
            i.inviter_id,
            i.expires_at,
            i.created_at,
            pl.name AS playlist_title,
            pl.cover_url AS playlist_cover_url,
            inv.display_name AS inviter_name,
            inv.avatar_url AS inviter_avatar_url
        FROM public.playlist_invites i
        JOIN public.playlists pl ON pl.id = i.playlist_id
        LEFT JOIN public.profiles inv ON inv.id = i.inviter_id
        WHERE i.invitee_user_id = v_uid
          AND i.status = 'pending'
          AND i.expires_at > now()
          AND COALESCE(pl.deleted, FALSE) = FALSE
    ),
    track_counts AS (
        SELECT pt.playlist_id, COUNT(*)::INTEGER AS track_count
        FROM public.playlist_tracks pt
        WHERE COALESCE(pt.deleted, FALSE) = FALSE
          AND pt.playlist_id IN (SELECT playlist_id FROM visible_invites)
        GROUP BY pt.playlist_id
    )
    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'invite_id',          vi.id::TEXT,
                'playlist_id',        vi.playlist_id::TEXT,
                'playlist_title',     vi.playlist_title,
                'playlist_cover_url', vi.playlist_cover_url,
                'track_count',        COALESCE(tc.track_count, 0),
                'role',               vi.role,
                'inviter_id',         vi.inviter_id::TEXT,
                'inviter_name',       vi.inviter_name,
                'inviter_avatar_url', vi.inviter_avatar_url,
                'expires_at',         vi.expires_at,
                'created_at',         vi.created_at
            )
            ORDER BY vi.created_at DESC
        ),
        '[]'::jsonb
    )
    INTO v_invites
    FROM visible_invites vi
    LEFT JOIN track_counts tc ON tc.playlist_id = vi.playlist_id;

    RETURN jsonb_build_object('status', 'OK', 'invites', v_invites);
END;
$$;

REVOKE ALL ON FUNCTION public.get_my_playlist_invites() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_my_playlist_invites() TO authenticated;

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

    WITH deleted_pls AS (
        SELECT
            pl.id,
            pl.name,
            pl.cover_url,
            pl.member_count,
            pl.deleted_at
        FROM public.playlists pl
        WHERE pl.user_id = v_uid
          AND COALESCE(pl.deleted, FALSE) = TRUE
          AND pl.deleted_at IS NOT NULL
          AND pl.deleted_at >= now() - INTERVAL '30 days'
    ),
    track_counts AS (
        SELECT pt.playlist_id, COUNT(*)::INTEGER AS track_count
        FROM public.playlist_tracks pt
        WHERE COALESCE(pt.deleted, FALSE) = FALSE
          AND pt.playlist_id IN (SELECT id FROM deleted_pls)
        GROUP BY pt.playlist_id
    )
    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'playlist_id',  dp.id::TEXT,
                'title',        dp.name,
                'cover_url',    dp.cover_url,
                'member_count', dp.member_count,
                'track_count',  COALESCE(tc.track_count, 0),
                'deleted_at',   dp.deleted_at,
                'expires_at',   dp.deleted_at + INTERVAL '30 days'
            )
            ORDER BY dp.deleted_at DESC
        ),
        '[]'::jsonb
    )
    INTO v_playlists
    FROM deleted_pls dp
    LEFT JOIN track_counts tc ON tc.playlist_id = dp.id;

    RETURN jsonb_build_object('status', 'OK', 'playlists', v_playlists);
END;
$$;

REVOKE ALL ON FUNCTION public.get_deleted_collaborative_playlists() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_deleted_collaborative_playlists() TO authenticated;

COMMIT;
