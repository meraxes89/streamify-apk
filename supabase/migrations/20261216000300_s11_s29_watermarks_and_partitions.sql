-- Phase 1 (S11/S22/S29): Monotonic telemetry watermarks, partitioned v5 retention,
-- and atomic epoch-fenced playback handoff CAS RPC.
-- Additive & backwards-compatible: v4 shims and sync_pull_telemetry_v5 are preserved.

BEGIN;

-- ============================================================================
-- 1. Universal O(1) Doorbell & Monotonic Telemetry Watermark
-- ============================================================================
ALTER TABLE public.user_sync_state
    ADD COLUMN IF NOT EXISTS activity_head_rev BIGINT NOT NULL DEFAULT 0;

ALTER TABLE public.playback_telemetry_v5
    ADD COLUMN IF NOT EXISTS user_telemetry_rev BIGINT NOT NULL DEFAULT 0;

CREATE INDEX IF NOT EXISTS idx_playback_telemetry_v5_user_rev
    ON public.playback_telemetry_v5 (user_id, user_telemetry_rev ASC);

-- Backfill monotonic per-user telemetry revisions for existing rows.
WITH numbered AS (
    SELECT
        user_id,
        event_id,
        ROW_NUMBER() OVER (
            PARTITION BY user_id
            ORDER BY created_at ASC, utc_ms ASC, event_id ASC
        )::BIGINT AS seq_rev
    FROM public.playback_telemetry_v5
)
UPDATE public.playback_telemetry_v5 t
SET user_telemetry_rev = n.seq_rev
FROM numbered n
WHERE t.user_id = n.user_id
  AND t.event_id = n.event_id
  AND t.user_telemetry_rev = 0;

INSERT INTO public.user_sync_state (user_id, head_rev, min_available_rev, activity_head_rev)
SELECT
    t.user_id,
    0,
    0,
    COALESCE(MAX(t.user_telemetry_rev), 0)
FROM public.playback_telemetry_v5 t
GROUP BY t.user_id
ON CONFLICT (user_id) DO UPDATE
SET activity_head_rev = GREATEST(public.user_sync_state.activity_head_rev, EXCLUDED.activity_head_rev),
    updated_at = now();

-- Bump activity_head_rev whenever user_listening_daily changes (universal doorbell for Plane B).
CREATE OR REPLACE FUNCTION public._tg_bump_activity_head_rev()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
    INSERT INTO public.user_sync_state (user_id, head_rev, min_available_rev, activity_head_rev, updated_at)
    VALUES (NEW.user_id, 0, 0, 1, now())
    ON CONFLICT (user_id) DO UPDATE
    SET activity_head_rev = public.user_sync_state.activity_head_rev + 1,
        updated_at = now();
    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS tg_user_listening_daily_bump_rev ON public.user_listening_daily;
CREATE TRIGGER tg_user_listening_daily_bump_rev
    AFTER INSERT OR UPDATE ON public.user_listening_daily
    FOR EACH ROW
    EXECUTE FUNCTION public._tg_bump_activity_head_rev();

-- Replace sync_push_telemetry_v5 to stamp gap-safe user_telemetry_rev & bump activity_head_rev.
CREATE OR REPLACE FUNCTION public.sync_push_telemetry_v5(p_events JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid UUID := auth.uid();
    v_inserted INT := 0;
    v_base_rev BIGINT := 0;
    v_new_rev BIGINT := 0;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED';
    END IF;

    IF p_events IS NULL OR jsonb_typeof(p_events) <> 'array' THEN
        RETURN jsonb_build_object('status', 'ok', 'inserted', 0, 'activity_head_rev', '0');
    END IF;

    INSERT INTO public.user_sync_state (user_id)
    VALUES (v_uid)
    ON CONFLICT (user_id) DO NOTHING;

    SELECT activity_head_rev INTO v_base_rev
    FROM public.user_sync_state
    WHERE user_id = v_uid
    FOR UPDATE;

    WITH parsed AS (
        SELECT
            elem->>'event_id' AS event_id,
            COALESCE(NULLIF(elem->>'record_type', ''), 'play') AS record_type,
            (elem->>'utc_ms')::BIGINT AS utc_ms,
            COALESCE((elem->>'tz_offset_min')::SMALLINT, 0) AS tz_offset_min,
            elem->>'video_id' AS video_id,
            COALESCE((elem->>'listened_ms')::BIGINT, 0) AS listened_ms,
            COALESCE(NULLIF(elem->>'outcome', ''), 'UNKNOWN') AS outcome,
            COALESCE(NULLIF(elem->>'platform', ''), 'UNKNOWN') AS platform,
            COALESCE((elem->>'qualified_for_core')::BOOLEAN, FALSE) AS qualified_for_core,
            jsonb_strip_nulls(COALESCE(elem->'ext', '{}'::JSONB)) AS ext
        FROM jsonb_array_elements(p_events) AS elem
        WHERE NULLIF(elem->>'event_id', '') IS NOT NULL
          AND NULLIF(elem->>'video_id', '') IS NOT NULL
          AND (elem->>'utc_ms') IS NOT NULL
        LIMIT 50
    ),
    fresh AS (
        SELECT
            p.*,
            ROW_NUMBER() OVER (ORDER BY p.utc_ms ASC, p.event_id ASC)::BIGINT AS rn
        FROM parsed p
        WHERE NOT EXISTS (
            SELECT 1 FROM public.playback_telemetry_v5 existing
            WHERE existing.user_id = v_uid AND existing.event_id = p.event_id
        )
    ),
    ins AS (
        INSERT INTO public.playback_telemetry_v5 (
            user_id, event_id, record_type, utc_ms, tz_offset_min,
            video_id, listened_ms, outcome, platform, qualified_for_core, ext, user_telemetry_rev
        )
        SELECT
            v_uid, event_id, record_type, utc_ms, tz_offset_min,
            video_id, listened_ms, outcome, platform, qualified_for_core, ext, v_base_rev + rn
        FROM fresh
        ON CONFLICT (user_id, event_id) DO NOTHING
        RETURNING user_telemetry_rev
    )
    SELECT count(*)::INT, COALESCE(MAX(user_telemetry_rev), v_base_rev)
    INTO v_inserted, v_new_rev
    FROM ins;

    IF v_inserted > 0 THEN
        UPDATE public.user_sync_state
        SET activity_head_rev = v_new_rev,
            updated_at = now()
        WHERE user_id = v_uid;
    END IF;

    -- Keep hot raw telemetry bounded to 18 months; older months live forever in wrapped_snapshots.
    DELETE FROM public.playback_telemetry_v5
    WHERE user_id = v_uid
      AND utc_ms < ((extract(epoch FROM (now() - INTERVAL '18 months')) * 1000)::BIGINT);

    RETURN jsonb_build_object(
        'status', 'ok',
        'inserted', v_inserted,
        'activity_head_rev', v_new_rev::TEXT
    );
END;
$$;

-- Gap-safe cursor pull for cross-device telemetry convergence.
CREATE OR REPLACE FUNCTION public.telemetry_pull_v5(
    p_since_rev BIGINT DEFAULT 0,
    p_limit INT DEFAULT 200
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_uid UUID := auth.uid();
    v_since BIGINT := GREATEST(COALESCE(p_since_rev, 0), 0);
    v_limit INT := LEAST(GREATEST(COALESCE(p_limit, 200), 1), 500);
    v_head_rev BIGINT := 0;
    v_rows JSONB := '[]'::JSONB;
    v_count INT := 0;
    v_has_more BOOLEAN := FALSE;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED';
    END IF;

    SELECT COALESCE(activity_head_rev, 0) INTO v_head_rev
    FROM public.user_sync_state
    WHERE user_id = v_uid;

    WITH scanned AS (
        SELECT
            user_telemetry_rev,
            event_id,
            record_type,
            utc_ms,
            tz_offset_min,
            video_id,
            listened_ms,
            outcome,
            platform,
            qualified_for_core,
            ext
        FROM public.playback_telemetry_v5
        WHERE user_id = v_uid
          AND user_telemetry_rev > v_since
        ORDER BY user_telemetry_rev ASC
        LIMIT v_limit + 1
    ),
    trimmed AS (
        SELECT * FROM scanned ORDER BY user_telemetry_rev ASC LIMIT v_limit
    )
    SELECT
        COALESCE(jsonb_agg(
            jsonb_build_object(
                'rev', user_telemetry_rev::TEXT,
                'event_id', event_id,
                'record_type', record_type,
                'utc_ms', utc_ms,
                'tz_offset_min', tz_offset_min,
                'video_id', video_id,
                'listened_ms', listened_ms,
                'outcome', outcome,
                'platform', platform,
                'qualified_for_core', qualified_for_core,
                'ext', ext
            ) ORDER BY user_telemetry_rev ASC
        ), '[]'::JSONB),
        (SELECT count(*) FROM scanned) > v_limit
    INTO v_rows, v_has_more
    FROM trimmed;

    RETURN jsonb_build_object(
        'status', 'ok',
        'events', v_rows,
        'head_rev', COALESCE(v_head_rev, 0)::TEXT,
        'has_more', COALESCE(v_has_more, FALSE)
    );
END;
$$;

REVOKE ALL ON FUNCTION public.telemetry_pull_v5(BIGINT, INT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.telemetry_pull_v5(BIGINT, INT) TO authenticated;

-- ============================================================================
-- 2. Partitioned Retention for sync_changelog_v5 & sync_mutations_applied
-- ============================================================================
CREATE TABLE IF NOT EXISTS public.sync_changelog_v5_part (
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    rev BIGINT NOT NULL,
    mutation_id UUID NOT NULL,
    entity_type TEXT NOT NULL,
    entity_key TEXT NOT NULL,
    op TEXT NOT NULL,
    occurred_hlc BIGINT NOT NULL,
    origin_device_id TEXT NOT NULL,
    payload JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, rev, created_at)
) PARTITION BY RANGE (created_at);

CREATE INDEX IF NOT EXISTS idx_sync_changelog_v5_part_created
    ON public.sync_changelog_v5_part (created_at);

CREATE TABLE IF NOT EXISTS public.sync_changelog_v5_y2026m11 PARTITION OF public.sync_changelog_v5_part
    FOR VALUES FROM ('2026-11-01 00:00:00+00') TO ('2026-12-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_changelog_v5_y2026m12 PARTITION OF public.sync_changelog_v5_part
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_changelog_v5_y2027m01 PARTITION OF public.sync_changelog_v5_part
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_changelog_v5_y2027m02 PARTITION OF public.sync_changelog_v5_part
    FOR VALUES FROM ('2027-02-01 00:00:00+00') TO ('2027-03-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_changelog_v5_y2027m03 PARTITION OF public.sync_changelog_v5_part
    FOR VALUES FROM ('2027-03-01 00:00:00+00') TO ('2027-04-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_changelog_v5_default PARTITION OF public.sync_changelog_v5_part
    DEFAULT;

INSERT INTO public.sync_changelog_v5_part
SELECT user_id, rev, mutation_id, entity_type, entity_key, op, occurred_hlc, origin_device_id, payload, created_at
FROM public.sync_changelog_v5;

DROP TABLE public.sync_changelog_v5;
ALTER TABLE public.sync_changelog_v5_part RENAME TO sync_changelog_v5;

ALTER TABLE public.sync_changelog_v5 ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.sync_changelog_v5 FORCE ROW LEVEL SECURITY;
REVOKE ALL ON public.sync_changelog_v5 FROM anon, authenticated;
GRANT SELECT ON public.sync_changelog_v5 TO authenticated;
DROP POLICY IF EXISTS sync_changelog_v5_select_own ON public.sync_changelog_v5;
CREATE POLICY sync_changelog_v5_select_own
    ON public.sync_changelog_v5 FOR SELECT TO authenticated
    USING ((SELECT auth.uid()) = user_id);

CREATE TABLE IF NOT EXISTS public.sync_mutations_applied_part (
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    mutation_id UUID NOT NULL,
    entity_type TEXT NOT NULL,
    entity_key TEXT NOT NULL,
    status TEXT NOT NULL,
    assigned_rev BIGINT,
    applied_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, mutation_id, applied_at)
) PARTITION BY RANGE (applied_at);

CREATE INDEX IF NOT EXISTS idx_sync_mutations_applied_part_lookup
    ON public.sync_mutations_applied_part (user_id, mutation_id);

CREATE TABLE IF NOT EXISTS public.sync_mutations_applied_y2026m11 PARTITION OF public.sync_mutations_applied_part
    FOR VALUES FROM ('2026-11-01 00:00:00+00') TO ('2026-12-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_mutations_applied_y2026m12 PARTITION OF public.sync_mutations_applied_part
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_mutations_applied_y2027m01 PARTITION OF public.sync_mutations_applied_part
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_mutations_applied_y2027m02 PARTITION OF public.sync_mutations_applied_part
    FOR VALUES FROM ('2027-02-01 00:00:00+00') TO ('2027-03-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_mutations_applied_y2027m03 PARTITION OF public.sync_mutations_applied_part
    FOR VALUES FROM ('2027-03-01 00:00:00+00') TO ('2027-04-01 00:00:00+00');
CREATE TABLE IF NOT EXISTS public.sync_mutations_applied_default PARTITION OF public.sync_mutations_applied_part
    DEFAULT;

INSERT INTO public.sync_mutations_applied_part
SELECT user_id, mutation_id, entity_type, entity_key, status, assigned_rev, applied_at
FROM public.sync_mutations_applied;

DROP TABLE public.sync_mutations_applied;
ALTER TABLE public.sync_mutations_applied_part RENAME TO sync_mutations_applied;

ALTER TABLE public.sync_mutations_applied ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.sync_mutations_applied FORCE ROW LEVEL SECURITY;
REVOKE ALL ON public.sync_mutations_applied FROM anon, authenticated;

-- O(1) monthly partition creator & dropper (replaces heavy DELETE scans).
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
    v_cutoff TIMESTAMPTZ := date_trunc('month', now() - p_retention);
    v_part RECORD;
    v_dropped INT := 0;
BEGIN
    FOR i IN 0..3 LOOP
        v_month := (date_trunc('month', now()) + (i || ' months')::INTERVAL)::DATE;
        v_end := (v_month + INTERVAL '1 month')::DATE;
        v_suffix := to_char(v_month, '"y"YYYY"m"MM');

        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS public.%I PARTITION OF public.sync_changelog_v5 FOR VALUES FROM (%L) TO (%L)',
            'sync_changelog_v5_' || v_suffix, v_month::TIMESTAMPTZ, v_end::TIMESTAMPTZ
        );
        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS public.%I PARTITION OF public.sync_mutations_applied FOR VALUES FROM (%L) TO (%L)',
            'sync_mutations_applied_' || v_suffix, v_month::TIMESTAMPTZ, v_end::TIMESTAMPTZ
        );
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
        v_month := to_date(substring(v_part.part_name FROM 'y([0-9]{4})m([0-9]{2})'), 'YYYYMM');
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
        v_month := to_date(substring(v_part.part_name FROM 'y([0-9]{4})m([0-9]{2})'), 'YYYYMM');
        IF (v_month + INTERVAL '1 month') <= v_cutoff THEN
            EXECUTE format('DROP TABLE IF EXISTS public.%I', v_part.part_name);
            v_dropped := v_dropped + 1;
        END IF;
    END LOOP;

    RETURN jsonb_build_object('status', 'ok', 'partitions_dropped', v_dropped);
END;
$$;

REVOKE ALL ON FUNCTION public.maintain_sync_v5_partitions(INTERVAL) FROM PUBLIC;

-- ============================================================================
-- 3. Source Context on Handoff Queue Snapshot & Atomic Epoch CAS RPC
-- ============================================================================
ALTER TABLE public.user_handoff_queue_snapshot
    ADD COLUMN IF NOT EXISTS source_context TEXT NOT NULL DEFAULT 'unknown',
    ADD COLUMN IF NOT EXISTS source_id TEXT,
    ADD COLUMN IF NOT EXISTS continuation_token TEXT;

CREATE OR REPLACE FUNCTION public.claim_active_playback_epoch(
    p_expected_epoch BIGINT,
    p_device_id TEXT,
    p_device_name TEXT DEFAULT 'Unknown Device',
    p_platform TEXT DEFAULT 'android',
    p_track_id TEXT DEFAULT NULL,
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
    v_dname TEXT := left(COALESCE(NULLIF(btrim(p_device_name), ''), 'Unknown Device'), 128);
    v_plat TEXT := CASE WHEN p_platform IN ('android', 'ios', 'desktop', 'web') THEN p_platform ELSE 'android' END;
    v_track TEXT := NULLIF(left(btrim(COALESCE(p_track_id, '')), 256), '');
    v_cur RECORD;
    v_new_epoch BIGINT;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED';
    END IF;

    SELECT * INTO v_cur
    FROM public.user_playback_handoff
    WHERE user_id = v_uid
    FOR UPDATE;

    IF NOT FOUND THEN
        IF v_track IS NULL THEN
            RETURN jsonb_build_object('status', 'NO_TRACK', 'handoff_epoch', '0');
        END IF;
        INSERT INTO public.user_playback_handoff (
            user_id, device_id, device_name, platform, track_id,
            position_ms, duration_ms, source_context, source_id,
            track_title, artist_name, artwork_url, handoff_epoch, captured_at, updated_at
        ) VALUES (
            v_uid, v_dev, v_dname, v_plat, v_track,
            GREATEST(COALESCE(p_position_ms, 0), 0), p_duration_ms,
            COALESCE(NULLIF(btrim(p_source_context), ''), 'unknown'), p_source_id,
            p_track_title, p_artist_name, p_artwork_url, 1, v_now, v_now
        );
        RETURN jsonb_build_object(
            'status', 'OK',
            'handoff_epoch', '1',
            'active_device_id', v_dev,
            'server_time_ms', (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT::TEXT
        );
    END IF;

    IF v_cur.handoff_epoch <> COALESCE(p_expected_epoch, -1) THEN
        RETURN jsonb_build_object(
            'status', 'CONFLICT',
            'handoff_epoch', v_cur.handoff_epoch::TEXT,
            'active_device_id', v_cur.device_id,
            'track_id', v_cur.track_id,
            'position_ms', v_cur.position_ms,
            'server_time_ms', (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT::TEXT
        );
    END IF;

    v_new_epoch := v_cur.handoff_epoch + 1;
    UPDATE public.user_playback_handoff
    SET
        device_id = v_dev,
        device_name = v_dname,
        platform = v_plat,
        track_id = COALESCE(v_track, v_cur.track_id),
        position_ms = GREATEST(COALESCE(p_position_ms, v_cur.position_ms), 0),
        duration_ms = COALESCE(p_duration_ms, v_cur.duration_ms),
        source_context = COALESCE(NULLIF(btrim(p_source_context), ''), v_cur.source_context),
        source_id = COALESCE(p_source_id, v_cur.source_id),
        track_title = COALESCE(p_track_title, v_cur.track_title),
        artist_name = COALESCE(p_artist_name, v_cur.artist_name),
        artwork_url = COALESCE(p_artwork_url, v_cur.artwork_url),
        handoff_epoch = v_new_epoch,
        captured_at = v_now,
        updated_at = v_now
    WHERE user_id = v_uid;

    RETURN jsonb_build_object(
        'status', 'OK',
        'handoff_epoch', v_new_epoch::TEXT,
        'active_device_id', v_dev,
        'server_time_ms', (EXTRACT(EPOCH FROM v_now) * 1000)::BIGINT::TEXT
    );
END;
$$;

REVOKE ALL ON FUNCTION public.claim_active_playback_epoch(
    BIGINT, TEXT, TEXT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT
) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.claim_active_playback_epoch(
    BIGINT, TEXT, TEXT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT
) TO authenticated;

COMMIT;
