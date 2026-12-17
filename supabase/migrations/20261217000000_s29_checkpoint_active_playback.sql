-- Step 3 (S29): Epoch-fenced solo playback checkpoint RPC for user_playback_handoff.
-- Updates track/position/metadata ONLY when handoff_epoch matches p_expected_epoch,
-- never incrementing handoff_epoch and never overwriting non-null metadata with nulls.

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
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED';
    END IF;

    IF v_track IS NULL THEN
        RETURN jsonb_build_object('status', 'NO_TRACK');
    END IF;

    UPDATE public.user_playback_handoff
    SET
        device_id = v_dev,
        track_id = v_track,
        position_ms = GREATEST(COALESCE(p_position_ms, 0), 0),
        duration_ms = COALESCE(p_duration_ms, duration_ms),
        source_context = COALESCE(NULLIF(btrim(p_source_context), ''), source_context),
        source_id = COALESCE(p_source_id, source_id),
        track_title = COALESCE(NULLIF(btrim(p_track_title), ''), track_title),
        artist_name = COALESCE(NULLIF(btrim(p_artist_name), ''), artist_name),
        artwork_url = COALESCE(NULLIF(btrim(p_artwork_url), ''), artwork_url),
        captured_at = v_now,
        updated_at = v_now
    WHERE user_id = v_uid
      AND handoff_epoch = p_expected_epoch;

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
