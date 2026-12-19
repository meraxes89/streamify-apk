-- ============================================================================
-- Migration: 20261219020000_fix_update_active_session_bootstrap.sql
-- Purpose:
--   Restore initial handoff bootstrap in update_active_session_v5() after
--   heartbeat_presence_v2() became read-only with respect to handoff_epoch
--   (20261219000000_s29_single_writer_handoff_and_cron.sql).
--
--   Single-writer invariant preserved:
--     - Only claim_active_playback_epoch() inserts/increments handoff_epoch.
--     - When p_is_playing = true and no user_playback_handoff row exists yet
--       for the user, update_active_session_v5() delegates initial ownership
--       creation to claim_active_playback_epoch(p_expected_epoch => 0, ...).
--     - When another device already owns handoff, update_active_session_v5()
--       does NOT steal or bump handoff_epoch; it passes p_expected_epoch => NULL
--       to heartbeat_presence_v2() so presence liveness is still recorded.
-- ============================================================================

BEGIN;

CREATE OR REPLACE FUNCTION public.update_active_session_v5(
    p_device_id       TEXT,
    p_device_name     TEXT,
    p_platform        TEXT,
    p_is_playing      BOOLEAN,
    p_track_id        TEXT,
    p_position_ms     BIGINT DEFAULT 0,
    p_duration_ms     BIGINT DEFAULT NULL,
    p_playback_rate   REAL DEFAULT 1.0,
    p_source_context  TEXT DEFAULT 'unknown',
    p_source_id       TEXT DEFAULT NULL,
    p_track_title     TEXT DEFAULT NULL,
    p_artist_name     TEXT DEFAULT NULL,
    p_artwork_url     TEXT DEFAULT NULL,
    p_queue_track_ids TEXT[] DEFAULT NULL,
    p_queue_index     INTEGER DEFAULT 0,
    p_shuffle_enabled BOOLEAN DEFAULT false,
    p_repeat_mode     TEXT DEFAULT 'off'
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_user_id        UUID := auth.uid();
    v_plane_c_res    JSONB;
    v_claim_res      JSONB;
    v_owner_device   TEXT;
    v_handoff_epoch  BIGINT;
    v_expected_epoch BIGINT;
    v_norm_queue     TEXT[] := '{}'::TEXT[];
    v_safe_index     INT := 0;
BEGIN
    IF v_user_id IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF public._plane_c_is_device_revoked(v_user_id, p_device_id) THEN
        RETURN jsonb_build_object('status', 'DEVICE_REVOKED');
    END IF;

    IF COALESCE(p_is_playing, false) THEN
        SELECT device_id, handoff_epoch
        INTO v_owner_device, v_handoff_epoch
        FROM public.user_playback_handoff
        WHERE user_id = v_user_id;

        IF NOT FOUND THEN
            v_claim_res := public.claim_active_playback_epoch(
                p_expected_epoch => 0,
                p_device_id      => p_device_id,
                p_device_name    => p_device_name,
                p_platform       => p_platform,
                p_track_id       => p_track_id,
                p_position_ms    => p_position_ms,
                p_duration_ms    => p_duration_ms,
                p_source_context => p_source_context,
                p_source_id      => p_source_id,
                p_track_title    => p_track_title,
                p_artist_name    => p_artist_name,
                p_artwork_url    => p_artwork_url
            );
            IF (v_claim_res->>'status') = 'OK' THEN
                v_owner_device := btrim(p_device_id);
                v_handoff_epoch := NULLIF(v_claim_res->>'handoff_epoch', '')::BIGINT;
            END IF;
        END IF;

        IF v_owner_device = btrim(p_device_id) THEN
            v_expected_epoch := v_handoff_epoch;
        ELSE
            v_expected_epoch := NULL;
        END IF;

        v_plane_c_res := public.heartbeat_presence_v2(
            p_device_id      => p_device_id,
            p_device_name    => p_device_name,
            p_platform       => p_platform,
            p_is_playing     => TRUE,
            p_track_id       => p_track_id,
            p_position_ms    => p_position_ms,
            p_duration_ms    => p_duration_ms,
            p_playback_rate  => p_playback_rate,
            p_source_context => p_source_context,
            p_source_id      => p_source_id,
            p_track_title    => p_track_title,
            p_artist_name    => p_artist_name,
            p_artwork_url    => p_artwork_url,
            p_expected_epoch => v_expected_epoch
        );
    ELSE
        v_plane_c_res := public.stop_presence(
            p_device_id      => p_device_id,
            p_reason         => 'paused',
            p_save_handoff   => TRUE,
            p_track_id       => p_track_id,
            p_position_ms    => p_position_ms,
            p_duration_ms    => p_duration_ms,
            p_source_context => p_source_context,
            p_source_id      => p_source_id,
            p_track_title    => p_track_title,
            p_artist_name    => p_artist_name,
            p_artwork_url    => p_artwork_url
        );
    END IF;

    IF (v_plane_c_res->>'status') <> 'OK' THEN
        RETURN v_plane_c_res;
    END IF;

    SELECT handoff_epoch INTO v_handoff_epoch
    FROM public.user_playback_handoff
    WHERE user_id = v_user_id;

    IF v_handoff_epoch IS NOT NULL AND p_queue_track_ids IS NOT NULL THEN
        SELECT COALESCE(array_agg(n.canonical_id ORDER BY limited.ord), '{}'::TEXT[])
        INTO v_norm_queue
        FROM (
            SELECT raw_id, ord
            FROM unnest(p_queue_track_ids) WITH ORDINALITY AS t(raw_id, ord)
            LIMIT 50
        ) limited
        CROSS JOIN LATERAL public._plane_d_normalize_track_id(limited.raw_id) n;

        v_safe_index := GREATEST(0, LEAST(COALESCE(p_queue_index, 0), GREATEST(cardinality(v_norm_queue) - 1, 0)));

        INSERT INTO public.user_handoff_queue_snapshot (
            user_id, handoff_epoch, device_id, queue_track_ids,
            queue_index, shuffle_enabled, repeat_mode, updated_at
        ) VALUES (
            v_user_id, v_handoff_epoch, btrim(p_device_id), v_norm_queue,
            v_safe_index, COALESCE(p_shuffle_enabled, false),
            CASE WHEN p_repeat_mode IN ('off', 'one', 'all') THEN p_repeat_mode ELSE 'off' END,
            clock_timestamp()
        )
        ON CONFLICT (user_id) DO UPDATE SET
            handoff_epoch   = EXCLUDED.handoff_epoch,
            device_id       = EXCLUDED.device_id,
            queue_track_ids = EXCLUDED.queue_track_ids,
            queue_index     = EXCLUDED.queue_index,
            shuffle_enabled = EXCLUDED.shuffle_enabled,
            repeat_mode     = EXCLUDED.repeat_mode,
            updated_at      = clock_timestamp();
    END IF;

    RETURN v_plane_c_res || jsonb_build_object(
        'handoff_epoch', COALESCE(v_handoff_epoch::TEXT, '0'),
        'queue_saved', (p_queue_track_ids IS NOT NULL AND v_handoff_epoch IS NOT NULL)
    );
END;
$$;

REVOKE ALL ON FUNCTION public.update_active_session_v5(TEXT,TEXT,TEXT,BOOLEAN,TEXT,BIGINT,BIGINT,REAL,TEXT,TEXT,TEXT,TEXT,TEXT,TEXT[],INTEGER,BOOLEAN,TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.update_active_session_v5(TEXT,TEXT,TEXT,BOOLEAN,TEXT,BIGINT,BIGINT,REAL,TEXT,TEXT,TEXT,TEXT,TEXT,TEXT[],INTEGER,BOOLEAN,TEXT) TO authenticated;

COMMIT;
