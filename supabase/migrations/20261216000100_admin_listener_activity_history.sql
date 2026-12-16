-- ============================================================================
-- Admin Command Center: per-listener activity rollup & listening history
-- ============================================================================
-- Additive only: two is_admin()-gated read RPCs for the full-screen listener
-- profile (S27). The source tables stay FORCE RLS owner-only — no admin
-- SELECT policies are added; these SECURITY DEFINER functions are the only
-- admin read path, mirroring get_admin_listener_devices.
--
-- get_admin_listener_activity reads the durable user_listening_daily rollup
-- (Plane B, survives raw-partition retention). get_admin_listener_history
-- pages user_listening_history newest-first with the denormalized
-- title/artist/artwork snapshots, so no catalog join is needed.

CREATE OR REPLACE FUNCTION public.get_admin_listener_activity(
    p_user_id UUID,
    p_days INT DEFAULT 30
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_days INT := LEAST(GREATEST(COALESCE(p_days, 30), 1), 90);
    v_rows JSONB;
    v_totals JSONB;
    v_busiest JSONB;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF p_user_id IS NULL THEN
        RAISE EXCEPTION 'user_id must not be null' USING ERRCODE = '22023';
    END IF;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'date', d.listen_date,
                'plays', d.play_count,
                'listening_seconds', d.listening_seconds,
                'distinct_tracks', d.distinct_tracks
            )
            ORDER BY d.listen_date
        ),
        '[]'::jsonb
    )
    INTO v_rows
    FROM (
        SELECT listen_date, play_count, listening_seconds, distinct_tracks
        FROM public.user_listening_daily
        WHERE user_id = p_user_id
          AND listen_date >= (CURRENT_DATE - (v_days - 1))
        ORDER BY listen_date
    ) d;

    SELECT jsonb_build_object(
        'plays', COALESCE(SUM(play_count), 0),
        'listening_seconds', COALESCE(SUM(listening_seconds), 0),
        'active_days', COUNT(*)
    )
    INTO v_totals
    FROM public.user_listening_daily
    WHERE user_id = p_user_id
      AND listen_date >= (CURRENT_DATE - (v_days - 1));

    SELECT jsonb_build_object(
        'date', listen_date,
        'plays', play_count,
        'listening_seconds', listening_seconds
    )
    INTO v_busiest
    FROM public.user_listening_daily
    WHERE user_id = p_user_id
      AND listen_date >= (CURRENT_DATE - (v_days - 1))
    ORDER BY play_count DESC, listen_date DESC
    LIMIT 1;

    RETURN jsonb_build_object(
        'user_id', p_user_id,
        'computed_at', now(),
        'window_days', v_days,
        'activity', v_rows,
        'totals', v_totals,
        'busiest_day', v_busiest
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_admin_listener_activity(UUID, INT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_admin_listener_activity(UUID, INT) TO authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_admin_listener_history(
    p_user_id UUID,
    p_limit INT DEFAULT 50,
    p_offset INT DEFAULT 0
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_limit INT := LEAST(GREATEST(COALESCE(p_limit, 50), 1), 100);
    v_offset INT := GREATEST(COALESCE(p_offset, 0), 0);
    v_items JSONB;
    v_total BIGINT;
BEGIN
    IF NOT public.is_admin() THEN
        RAISE EXCEPTION 'admin privileges required' USING ERRCODE = '42501';
    END IF;

    IF p_user_id IS NULL THEN
        RAISE EXCEPTION 'user_id must not be null' USING ERRCODE = '22023';
    END IF;

    SELECT COUNT(*) INTO v_total
    FROM public.user_listening_history
    WHERE user_id = p_user_id;

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'client_event_id', h.client_event_id,
                'track_id', h.track_id,
                'title', COALESCE(h.track_title, 'Unknown Track'),
                'artist_name', COALESCE(h.artist_name, 'Unknown Artist'),
                'artwork_url', h.artwork_url,
                'duration_sec', h.track_duration_sec,
                'listened_duration_sec', h.listened_duration_sec,
                'played_at', h.played_at,
                'play_counted', h.play_counted,
                'source_context', h.source_context
            )
            ORDER BY h.played_at DESC, h.client_event_id DESC
        ),
        '[]'::jsonb
    )
    INTO v_items
    FROM (
        SELECT
            client_event_id, track_id, track_title, artist_name, artwork_url,
            track_duration_sec, listened_duration_sec, played_at,
            play_counted, source_context
        FROM public.user_listening_history
        WHERE user_id = p_user_id
        ORDER BY played_at DESC, client_event_id DESC
        LIMIT v_limit OFFSET v_offset
    ) h;

    RETURN jsonb_build_object(
        'user_id', p_user_id,
        'computed_at', now(),
        'total_count', v_total,
        'items', v_items
    );
END;
$$;

REVOKE ALL ON FUNCTION public.get_admin_listener_history(UUID, INT, INT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_admin_listener_history(UUID, INT, INT) TO authenticated, service_role;
