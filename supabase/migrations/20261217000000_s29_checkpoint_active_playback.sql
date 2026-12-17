-- Step 3 (S29): Epoch-fenced solo playback checkpoint RPC for user_playback_handoff.
-- Inserts on first solo session at p_expected_epoch = 1 or updates ONLY when
-- handoff_epoch matches p_expected_epoch, never incrementing handoff_epoch.

BEGIN;

CREATE OR REPLACE FUNCTION public.checkpoint_active_playback(
    p_expected_epoch BIGINT,
    p_device_id TEXT,
    p_track_id TEXT,
    p_position_ms BIGINT DEFAULT 0,
    p_duration_ms BIGINT DEFAULT NULL,
    p_source_context TEXT DEFAULT 'unknown',
    p_source_id TEXT DEFAULT NULL,
    p_track_title TEXT DEFAULT NULL,
    p_artist_name TEXT DEFAULT NULL,
    p_artwork_url TEXT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid UUID := auth.uid();
    v_now TIMESTAMPTZ := clock_timestamp();
    v_dev TEXT := left(COALESCE(NULLIF(btrim(p_device_id), ''), 'unknown'), 128);
    v_track TEXT := NULLIF(left(btrim(COALESCE(p_track_id, '')), 256), '');
    v_ctx TEXT := COALESCE(NULLIF(btrim(p_source_context), ''), 'unknown');
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED';
    END IF;

    IF v_track IS NULL THEN
        RETURN jsonb_build_object('status', 'NO_TRACK');
    END IF;

    INSERT INTO public.user_playback_handoff (
        user_id, device_id, device_name, platform, track_id,
        position_ms, duration_ms, source_context, source_id,
        track_title, artist_name, artwork_url, handoff_epoch, captured_at, updated_at
    ) VALUES (
        v_uid, v_dev, 'Unknown Device', 'android', v_track,
        GREATEST(COALESCE(p_position_ms, 0), 0), p_duration_ms,
        v_ctx, p_source_id,
        NULLIF(btrim(p_track_title), ''), NULLIF(btrim(p_artist_name), ''), NULLIF(btrim(p_artwork_url), ''),
        GREATEST(COALESCE(p_expected_epoch, 1), 1), v_now, v_now
    )
    ON CONFLICT (user_id) DO UPDATE
    SET
        device_id = EXCLUDED.device_id,
        track_id = EXCLUDED.track_id,
        position_ms = EXCLUDED.position_ms,
        duration_ms = COALESCE(EXCLUDED.duration_ms, public.user_playback_handoff.duration_ms),
        source_context = COALESCE(NULLIF(btrim(EXCLUDED.source_context), ''), public.user_playback_handoff.source_context),
        source_id = EXCLUDED.source_id,
        track_title = COALESCE(EXCLUDED.track_title, public.user_playback_handoff.track_title),
        artist_name = COALESCE(EXCLUDED.artist_name, public.user_playback_handoff.artist_name),
        artwork_url = COALESCE(EXCLUDED.artwork_url, public.user_playback_handoff.artwork_url),
        captured_at = v_now,
        updated_at = v_now
    WHERE public.user_playback_handoff.handoff_epoch = p_expected_epoch;

    IF NOT FOUND THEN
        RETURN jsonb_build_object(
            'status', 'STALE_EPOCH',
            'server_time_ms', (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT::TEXT
        );
    END IF;

    RETURN jsonb_build_object(
        'status', 'OK',
        'handoff_epoch', p_expected_epoch::TEXT,
        'server_time_ms', (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT::TEXT
    );
END;
$$;

REVOKE ALL ON FUNCTION public.checkpoint_active_playback(
    BIGINT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT
) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.checkpoint_active_playback(
    BIGINT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT
) TO authenticated;

COMMIT;
