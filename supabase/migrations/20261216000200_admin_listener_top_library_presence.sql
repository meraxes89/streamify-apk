-- ============================================================================
-- Admin Command Center: per-listener top tracks/artists, library, presence
-- ============================================================================
-- Additive only: three is_admin()-gated read RPCs for the full-screen
-- listener profile (S27). Source tables stay FORCE RLS owner-only; these
-- SECURITY DEFINER functions are the only admin read path (same pattern as
-- get_admin_listener_devices / get_admin_listener_activity).
--
-- get_admin_listener_top aggregates the listener's own counted plays
-- server-side (never client-side over a history page) and joins the
-- canonical track_index metadata, mirroring get_admin_top_tracks.
-- get_admin_listener_library returns counts and playlist summaries only —
-- no track lists, no settings, no vault metadata.
-- get_admin_listener_presence returns the listener's live lease snapshot
-- (Plane C user_presence, ~45s TTL); expired/absent rows read as not live.

CREATE OR REPLACE FUNCTION public.get_admin_listener_top(
    p_user_id UUID,
    p_limit INT DEFAULT 10,
    p_window_days INT DEFAULT 30
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_limit INT := LEAST(GREATEST(COALESCE(p_limit, 10), 1), 50);
    v_days INT := LEAST(GREATEST(COALESCE(p_window_days, 30), 1), 365);
    v_tracks JSONB;
    v_artists JSONB;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF p_user_id IS NULL THEN
        RAISE EXCEPTION 'user_id must not be null' USING ERRCODE = '22023';
    END IF;

    WITH agg AS (
        SELECT
            COALESCE(n.canonical_id, h.track_id) AS canonical_track_id,
            COUNT(*)::BIGINT                     AS play_count,
            COALESCE(SUM(h.listened_duration_sec), 0)::BIGINT AS total_listened_sec,
            MAX(h.played_at)                     AS last_played_at
        FROM public.user_listening_history h
        LEFT JOIN LATERAL public._plane_d_normalize_track_id(h.track_id) n ON TRUE
        WHERE h.user_id = p_user_id
          AND h.played_at >= now() - make_interval(days => v_days)
          AND h.play_counted
        GROUP BY COALESCE(n.canonical_id, h.track_id)
        ORDER BY play_count DESC, total_listened_sec DESC
        LIMIT v_limit
    )
    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'track_id', a.canonical_track_id,
                'title', COALESCE(t.title, 'Unknown Track'),
                'artist_name', COALESCE(t.artist_name, 'Unknown Artist'),
                'thumb_url', t.thumb_url,
                'duration_sec', t.duration_sec,
                'metadata_authority', COALESCE(t.metadata_authority, 0),
                'play_count', a.play_count,
                'total_listened_sec', a.total_listened_sec,
                'last_played_at', a.last_played_at
            )
            ORDER BY a.play_count DESC, a.total_listened_sec DESC
        ),
        '[]'::jsonb
    )
    INTO v_tracks
    FROM agg a
    LEFT JOIN public.track_index t ON t.id = a.canonical_track_id;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'artist_name', a.artist_name,
                'play_count', a.play_count,
                'total_listened_sec', a.total_listened_sec,
                'thumb_url', a.thumb_url
            )
            ORDER BY a.play_count DESC, a.total_listened_sec DESC
        ),
        '[]'::jsonb
    )
    INTO v_artists
    FROM (
        SELECT
            COALESCE(NULLIF(h.artist_name, ''), 'Unknown Artist') AS artist_name,
            COUNT(*)::BIGINT AS play_count,
            COALESCE(SUM(h.listened_duration_sec), 0)::BIGINT AS total_listened_sec,
            (array_agg(h.artwork_url ORDER BY h.played_at DESC))[1] AS thumb_url
        FROM public.user_listening_history h
        WHERE h.user_id = p_user_id
          AND h.played_at >= now() - make_interval(days => v_days)
          AND h.play_counted
        GROUP BY COALESCE(NULLIF(h.artist_name, ''), 'Unknown Artist')
        ORDER BY play_count DESC, total_listened_sec DESC
        LIMIT 5
    ) a;

    RETURN jsonb_build_object(
        'user_id', p_user_id,
        'computed_at', now(),
        'window_days', v_days,
        'tracks', v_tracks,
        'artists', v_artists
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_admin_listener_top(UUID, INT, INT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_admin_listener_top(UUID, INT, INT) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_admin_listener_library(
    p_user_id UUID
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_likes BIGINT;
    v_favorites JSONB;
    v_library_tracks BIGINT;
    v_podcasts BIGINT;
    v_playlists JSONB;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF p_user_id IS NULL THEN
        RAISE EXCEPTION 'user_id must not be null' USING ERRCODE = '22023';
    END IF;

    SELECT COUNT(*) INTO v_likes
    FROM public.user_likes
    WHERE user_id = p_user_id AND NOT deleted;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object('item_type', f.item_type, 'count', f.cnt)
            ORDER BY f.cnt DESC
        ),
        '[]'::jsonb
    )
    INTO v_favorites
    FROM (
        SELECT item_type, COUNT(*)::BIGINT AS cnt
        FROM public.user_item_favorites
        WHERE user_id = p_user_id AND NOT deleted
        GROUP BY item_type
    ) f;

    SELECT COUNT(*) INTO v_library_tracks
    FROM public.user_library_tracks
    WHERE user_id = p_user_id AND deleted_at IS NULL;

    SELECT COUNT(*) INTO v_podcasts
    FROM public.user_podcast_episode_state
    WHERE user_id = p_user_id AND NOT completed AND position_sec > 0;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'id', p.id,
                'name', p.name,
                'track_count', p.track_count,
                'is_public', p.is_public,
                'updated_at', p.updated_at
            )
            ORDER BY p.updated_at DESC
        ),
        '[]'::jsonb
    )
    INTO v_playlists
    FROM (
        SELECT
            pl.id,
            pl.name,
            pl.is_public,
            pl.updated_at,
            (
                SELECT COUNT(*)::BIGINT
                FROM public.playlist_tracks pt
                WHERE pt.playlist_id = pl.id AND NOT pt.deleted
            ) AS track_count
        FROM public.playlists pl
        WHERE pl.user_id = p_user_id AND NOT pl.deleted
        ORDER BY pl.updated_at DESC
        LIMIT 25
    ) p;

    RETURN jsonb_build_object(
        'user_id', p_user_id,
        'computed_at', now(),
        'likes_count', v_likes,
        'favorites_by_type', v_favorites,
        'library_tracks_count', v_library_tracks,
        'podcasts_in_progress', v_podcasts,
        'playlists', v_playlists
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_admin_listener_library(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_admin_listener_library(UUID) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_admin_listener_presence(
    p_user_id UUID
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_row RECORD;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF p_user_id IS NULL THEN
        RAISE EXCEPTION 'user_id must not be null' USING ERRCODE = '22023';
    END IF;

    SELECT
        device_id, device_name, platform, track_id, track_title, artist_name,
        artwork_url, position_ms, duration_ms, is_playing, state_captured_at
    INTO v_row
    FROM public.user_presence
    WHERE user_id = p_user_id
      AND expires_at > now()
    ORDER BY updated_at DESC
    LIMIT 1;

    IF NOT FOUND THEN
        RETURN jsonb_build_object(
            'user_id', p_user_id,
            'computed_at', now(),
            'is_live', false
        );
    END IF;

    RETURN jsonb_build_object(
        'user_id', p_user_id,
        'computed_at', now(),
        'is_live', true,
        'device_id', v_row.device_id,
        'device_name', v_row.device_name,
        'platform', v_row.platform,
        'track_id', v_row.track_id,
        'track_title', v_row.track_title,
        'artist_name', v_row.artist_name,
        'artwork_url', v_row.artwork_url,
        'position_ms', v_row.position_ms,
        'duration_ms', v_row.duration_ms,
        'is_playing', v_row.is_playing,
        'captured_at', v_row.state_captured_at
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_admin_listener_presence(UUID) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_admin_listener_presence(UUID) TO authenticated, service_role;
