-- S29 / S11 Single-Writer Hardening (P0-1 & P0-4):
-- 1. P0-1: heartbeat_presence_v2 stops mutating user_playback_handoff.handoff_epoch.
--    Fleet liveness writes user_presence only; optional telemetry refresh on
--    user_playback_handoff is strictly CAS-gated by (device_id, p_expected_epoch),
--    and every response returns authoritative (active_device_id, handoff_epoch, epoch_matched).
--    Adds trailing p_expected_epoch BIGINT DEFAULT NULL after dropping the 15-arg
--    overload so PostgREST stays unambiguous and existing 15-arg callers keep working.
-- 2. P0-4: Hardens maintain_sync_v5_partitions with lock_timeout/statement_timeout,
--    checks in the daily pg_cron schedule idempotently (replacing any ad-hoc
--    sync_v5_partition_retention job), and runs it once immediately.

BEGIN;

-- ============================================================================
-- 1. P0-1: Single-writer handoff_epoch in heartbeat_presence_v2
-- ============================================================================

DROP FUNCTION IF EXISTS public.heartbeat_presence_v2(
    TEXT, TEXT, TEXT, BOOLEAN, TEXT, BIGINT, BIGINT, REAL, SMALLINT,
    INT, TEXT, TEXT, TEXT, TEXT, TEXT
);

CREATE OR REPLACE FUNCTION public.heartbeat_presence_v2(
    p_device_id      TEXT,
    p_device_name    TEXT,
    p_platform       TEXT,
    p_is_playing     BOOLEAN,
    p_track_id       TEXT DEFAULT NULL,
    p_position_ms    BIGINT DEFAULT 0,
    p_duration_ms    BIGINT DEFAULT NULL,
    p_playback_rate  REAL DEFAULT 1.0,
    p_volume_pct     SMALLINT DEFAULT NULL,
    p_lease_ttl_sec  INT DEFAULT 45,
    p_source_context TEXT DEFAULT 'unknown',
    p_source_id      TEXT DEFAULT NULL,
    p_track_title    TEXT DEFAULT NULL,
    p_artist_name    TEXT DEFAULT NULL,
    p_artwork_url    TEXT DEFAULT NULL,
    p_expected_epoch BIGINT DEFAULT NULL
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_user_id          UUID := auth.uid();
    v_now              TIMESTAMPTZ := clock_timestamp();
    v_device_id        TEXT;
    v_ttl              INTERVAL := make_interval(secs => LEAST(GREATEST(COALESCE(p_lease_ttl_sec, 45), 20), 75));
    v_expires_at       TIMESTAMPTZ := v_now + v_ttl;
    v_pos              BIGINT := GREATEST(0, LEAST(COALESCE(p_position_ms, 0), 86400000));
    v_dur              BIGINT := CASE WHEN p_duration_ms IS NOT NULL THEN GREATEST(0, LEAST(p_duration_ms, 86400000)) ELSE NULL END;
    v_rate             REAL := GREATEST(0.0, LEAST(COALESCE(p_playback_rate, 1.0), 4.0));
    v_vol              SMALLINT := CASE WHEN p_volume_pct IS NOT NULL THEN GREATEST(0, LEAST(p_volume_pct, 100)) ELSE NULL END;
    v_state_seq        BIGINT;
    v_active_device_id TEXT;
    v_handoff_epoch    BIGINT;
    v_epoch_matched    BOOLEAN := FALSE;
    v_others           JSONB;
BEGIN
    IF v_user_id IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_device_id IS NULL OR char_length(btrim(p_device_id)) NOT BETWEEN 1 AND 128 THEN
        RETURN jsonb_build_object('status', 'INVALID_DEVICE_ID');
    END IF;

    IF p_platform NOT IN ('android', 'ios', 'desktop', 'web') THEN
        RETURN jsonb_build_object('status', 'INVALID_PLATFORM');
    END IF;

    v_device_id := btrim(p_device_id);

    IF public._plane_c_is_device_revoked(v_user_id, v_device_id) THEN
        RETURN jsonb_build_object('status', 'DEVICE_REVOKED');
    END IF;

    -- Fleet liveness only: any authenticated, non-revoked device may update its own row.
    INSERT INTO public.user_presence (
        user_id, device_id, device_name, platform, is_playing,
        track_id, position_ms, duration_ms, playback_rate, volume_pct,
        track_title, artist_name, artwork_url,
        state_seq, state_captured_at, expires_at, updated_at
    ) VALUES (
        v_user_id, v_device_id, left(COALESCE(NULLIF(btrim(p_device_name), ''), 'Unknown Device'), 128),
        p_platform, COALESCE(p_is_playing, false),
        left(p_track_id, 256), v_pos, v_dur, v_rate, v_vol,
        p_track_title, p_artist_name, p_artwork_url,
        1, v_now, v_expires_at, v_now
    )
    ON CONFLICT (user_id, device_id) DO UPDATE SET
        device_name       = EXCLUDED.device_name,
        platform          = EXCLUDED.platform,
        is_playing        = EXCLUDED.is_playing,
        track_id          = EXCLUDED.track_id,
        position_ms       = EXCLUDED.position_ms,
        duration_ms       = EXCLUDED.duration_ms,
        playback_rate     = EXCLUDED.playback_rate,
        volume_pct        = EXCLUDED.volume_pct,
        track_title       = EXCLUDED.track_title,
        artist_name       = EXCLUDED.artist_name,
        artwork_url       = EXCLUDED.artwork_url,
        state_seq         = user_presence.state_seq + 1,
        state_captured_at = v_now,
        expires_at        = v_expires_at,
        updated_at        = v_now
    RETURNING state_seq INTO v_state_seq;

    -- Optional telemetry refresh on user_playback_handoff:
    -- NEVER inserts a new ownership row and NEVER increments handoff_epoch.
    -- Only the current owner presenting the exact expected epoch may refresh fields.
    IF p_expected_epoch IS NOT NULL
       AND p_track_id IS NOT NULL
       AND char_length(btrim(p_track_id)) BETWEEN 1 AND 256 THEN
        UPDATE public.user_playback_handoff
        SET position_ms    = v_pos,
            duration_ms    = COALESCE(v_dur, duration_ms),
            track_id       = btrim(p_track_id),
            source_context = COALESCE(NULLIF(btrim(p_source_context), ''), source_context),
            source_id      = COALESCE(p_source_id, source_id),
            track_title    = COALESCE(p_track_title, track_title),
            artist_name    = COALESCE(p_artist_name, artist_name),
            artwork_url    = COALESCE(p_artwork_url, artwork_url),
            captured_at    = v_now,
            updated_at     = v_now
        WHERE user_id = v_user_id
          AND device_id = v_device_id
          AND handoff_epoch = p_expected_epoch;
    END IF;

    -- Always read and return authoritative fencing state from user_playback_handoff.
    SELECT h.device_id, h.handoff_epoch
    INTO v_active_device_id, v_handoff_epoch
    FROM public.user_playback_handoff h
    WHERE h.user_id = v_user_id;

    v_epoch_matched := (
        v_handoff_epoch IS NOT NULL
        AND v_active_device_id = v_device_id
        AND (p_expected_epoch IS NULL OR v_handoff_epoch = p_expected_epoch)
    );

    PERFORM public._plane_c_touch_activity(v_user_id, v_device_id, p_platform);

    SELECT COALESCE(
        jsonb_agg(
            jsonb_build_object(
                'device_id', device_id,
                'device_name', device_name,
                'platform', platform,
                'is_playing', is_playing,
                'expires_at', expires_at
            )
            ORDER BY is_playing DESC, updated_at DESC
        ),
        '[]'::jsonb
    )
    INTO v_others
    FROM public.user_presence
    WHERE user_id = v_user_id
      AND device_id <> v_device_id
      AND expires_at > v_now;

    RETURN jsonb_build_object(
        'status', 'OK',
        'server_time_ms', (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT::TEXT,
        'state_seq', v_state_seq::TEXT,
        'expires_at', v_expires_at,
        'active_device_id', v_active_device_id,
        'handoff_epoch', v_handoff_epoch,
        'epoch_matched', v_epoch_matched,
        'other_active_devices', v_others
    );
END;
$$;

REVOKE ALL ON FUNCTION public.heartbeat_presence_v2(
    TEXT, TEXT, TEXT, BOOLEAN, TEXT, BIGINT, BIGINT, REAL, SMALLINT,
    INT, TEXT, TEXT, TEXT, TEXT, TEXT, BIGINT
) FROM PUBLIC, anon;

GRANT EXECUTE ON FUNCTION public.heartbeat_presence_v2(
    TEXT, TEXT, TEXT, BOOLEAN, TEXT, BIGINT, BIGINT, REAL, SMALLINT,
    INT, TEXT, TEXT, TEXT, TEXT, TEXT, BIGINT
) TO authenticated, service_role;

-- ============================================================================
-- 2. P0-4: Lock-hardened maintain_sync_v5_partitions + idempotent pg_cron job
-- ============================================================================

CREATE OR REPLACE FUNCTION public.maintain_sync_v5_partitions(p_retention INTERVAL DEFAULT INTERVAL '60 days')
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_month DATE;
    v_end DATE;
    v_suffix TEXT;
    v_cl_name TEXT;
    v_ma_name TEXT;
    v_cutoff TIMESTAMPTZ := date_trunc('month', now() - p_retention);
    v_part RECORD;
    v_dropped INT := 0;
BEGIN
    -- Tight timeouts so partition DDL never piles up incoming sync writes.
    SET LOCAL lock_timeout = '2s';
    SET LOCAL statement_timeout = '15s';

    FOR i IN 0..3 LOOP
        v_month := (date_trunc('month', now()) + (i || ' months')::INTERVAL)::DATE;
        v_end := (v_month + INTERVAL '1 month')::DATE;
        v_suffix := to_char(v_month, '"y"YYYY"m"MM');
        v_cl_name := 'sync_changelog_v5_' || v_suffix;
        v_ma_name := 'sync_mutations_applied_' || v_suffix;

        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS public.%I PARTITION OF public.sync_changelog_v5 FOR VALUES FROM (%L) TO (%L)',
            v_cl_name, v_month::TIMESTAMPTZ, v_end::TIMESTAMPTZ
        );
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', v_cl_name);
        EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', v_cl_name);
        EXECUTE format('REVOKE ALL ON public.%I FROM PUBLIC, anon, authenticated', v_cl_name);
        EXECUTE format('GRANT SELECT ON public.%I TO authenticated', v_cl_name);
        EXECUTE format('DROP POLICY IF EXISTS sync_changelog_v5_select_own ON public.%I', v_cl_name);
        EXECUTE format(
            'CREATE POLICY sync_changelog_v5_select_own ON public.%I FOR SELECT TO authenticated USING ((SELECT auth.uid()) = user_id)',
            v_cl_name
        );

        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS public.%I PARTITION OF public.sync_mutations_applied FOR VALUES FROM (%L) TO (%L)',
            v_ma_name, v_month::TIMESTAMPTZ, v_end::TIMESTAMPTZ
        );
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', v_ma_name);
        EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', v_ma_name);
        EXECUTE format('REVOKE ALL ON public.%I FROM PUBLIC, anon, authenticated', v_ma_name);
    END LOOP;

    FOR v_part IN
        SELECT c.relname AS part_name,
               pg_get_expr(c.relpartbound, c.oid) AS bound_expr
        FROM pg_inherits inh
        JOIN pg_class c ON c.oid = inh.inhrelid
        JOIN pg_class p ON p.oid = inh.inhparent
        WHERE p.relname = 'sync_changelog_v5'
          AND c.relname ~ '^sync_changelog_v5_y[0-9]{4}m[0-9]{2}$'
    LOOP
        v_month := to_date(substring(v_part.part_name FROM 'y([0-9]{4}m[0-9]{2})$'), 'YYYY"m"MM');
        IF (v_month + INTERVAL '1 month') <= v_cutoff THEN
            EXECUTE format(
                'WITH doomed AS (SELECT user_id, MAX(rev) AS max_rev FROM public.%I GROUP BY user_id) ' ||
                'UPDATE public.user_sync_state s SET min_available_rev = GREATEST(s.min_available_rev, d.max_rev), updated_at = now() ' ||
                'FROM doomed d WHERE s.user_id = d.user_id',
                v_part.part_name
            );
            EXECUTE format('DROP TABLE IF EXISTS public.%I', v_part.part_name);
            v_dropped := v_dropped + 1;
        END IF;
    END LOOP;

    FOR v_part IN
        SELECT c.relname AS part_name
        FROM pg_inherits inh
        JOIN pg_class c ON c.oid = inh.inhrelid
        JOIN pg_class p ON p.oid = inh.inhparent
        WHERE p.relname = 'sync_mutations_applied'
          AND c.relname ~ '^sync_mutations_applied_y[0-9]{4}m[0-9]{2}$'
    LOOP
        v_month := to_date(substring(v_part.part_name FROM 'y([0-9]{4}m[0-9]{2})$'), 'YYYY"m"MM');
        IF (v_month + INTERVAL '1 month') <= v_cutoff THEN
            EXECUTE format('DROP TABLE IF EXISTS public.%I', v_part.part_name);
            v_dropped := v_dropped + 1;
        END IF;
    END LOOP;

    RETURN jsonb_build_object('status', 'ok', 'partitions_dropped', v_dropped);
END;
$$;

REVOKE ALL ON FUNCTION public.maintain_sync_v5_partitions(INTERVAL) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.maintain_sync_v5_partitions(INTERVAL) TO service_role;

DO $$
DECLARE
    v_job_id BIGINT;
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_cron') THEN
        -- Remove any previous/ad-hoc schedule so exactly one job owns partition maintenance.
        FOR v_job_id IN
            SELECT jobid FROM cron.job
            WHERE jobname IN ('maintain_sync_v5_partitions', 'sync_v5_partition_retention')
        LOOP
            PERFORM cron.unschedule(v_job_id);
        END LOOP;

        PERFORM cron.schedule(
            'maintain_sync_v5_partitions',
            '17 3 * * *',
            $job$SELECT public.maintain_sync_v5_partitions(INTERVAL '60 days');$job$
        );
    END IF;
END;
$$;

SELECT public.maintain_sync_v5_partitions(INTERVAL '60 days');

COMMIT;
