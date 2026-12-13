-- Wrapped Telemetry Phase 3: Tier 1 compact raw telemetry delta table + idempotent RPCs.
-- Tier 2 monthly/yearly rollups reuse existing wrapped_snapshots (upsert_wrapped_snapshot / fetch_wrapped_snapshots).

BEGIN;

CREATE TABLE IF NOT EXISTS public.playback_telemetry_v5 (
    user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
    event_id TEXT NOT NULL,
    record_type TEXT NOT NULL DEFAULT 'play',
    utc_ms BIGINT NOT NULL,
    tz_offset_min SMALLINT NOT NULL DEFAULT 0,
    video_id TEXT NOT NULL,
    listened_ms BIGINT NOT NULL DEFAULT 0,
    outcome TEXT NOT NULL DEFAULT 'UNKNOWN',
    platform TEXT NOT NULL DEFAULT 'UNKNOWN',
    qualified_for_core BOOLEAN NOT NULL DEFAULT FALSE,
    ext JSONB NOT NULL DEFAULT '{}'::JSONB,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (user_id, event_id)
);

CREATE INDEX IF NOT EXISTS idx_playback_telemetry_v5_user_utc
    ON public.playback_telemetry_v5 (user_id, utc_ms DESC);

ALTER TABLE public.playback_telemetry_v5 ENABLE ROW LEVEL SECURITY;

DROP POLICY IF EXISTS playback_telemetry_v5_owner_select ON public.playback_telemetry_v5;
CREATE POLICY playback_telemetry_v5_owner_select
    ON public.playback_telemetry_v5 FOR SELECT
    USING (auth.uid() = user_id);

DROP POLICY IF EXISTS playback_telemetry_v5_owner_insert ON public.playback_telemetry_v5;
CREATE POLICY playback_telemetry_v5_owner_insert
    ON public.playback_telemetry_v5 FOR INSERT
    WITH CHECK (auth.uid() = user_id);

DROP POLICY IF EXISTS playback_telemetry_v5_owner_delete ON public.playback_telemetry_v5;
CREATE POLICY playback_telemetry_v5_owner_delete
    ON public.playback_telemetry_v5 FOR DELETE
    USING (auth.uid() = user_id);

CREATE OR REPLACE FUNCTION public.sync_push_telemetry_v5(p_events JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_uid UUID := auth.uid();
    v_inserted INT := 0;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED';
    END IF;

    IF p_events IS NULL OR jsonb_typeof(p_events) <> 'array' THEN
        RETURN jsonb_build_object('status', 'ok', 'inserted', 0);
    END IF;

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
    ins AS (
        INSERT INTO public.playback_telemetry_v5 (
            user_id, event_id, record_type, utc_ms, tz_offset_min,
            video_id, listened_ms, outcome, platform, qualified_for_core, ext
        )
        SELECT
            v_uid, event_id, record_type, utc_ms, tz_offset_min,
            video_id, listened_ms, outcome, platform, qualified_for_core, ext
        FROM parsed
        ON CONFLICT (user_id, event_id) DO NOTHING
        RETURNING 1
    )
    SELECT count(*) INTO v_inserted FROM ins;

    -- Keep hot raw telemetry bounded to 18 months; older months live forever in wrapped_snapshots.
    DELETE FROM public.playback_telemetry_v5
    WHERE user_id = v_uid
      AND utc_ms < ((extract(epoch FROM (now() - INTERVAL '18 months')) * 1000)::BIGINT);

    RETURN jsonb_build_object('status', 'ok', 'inserted', v_inserted);
END;
$$;

CREATE OR REPLACE FUNCTION public.sync_pull_telemetry_v5(
    p_since_utc_ms BIGINT DEFAULT 0,
    p_limit INT DEFAULT 200
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
    v_uid UUID := auth.uid();
    v_rows JSONB;
BEGIN
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED';
    END IF;

    SELECT COALESCE(jsonb_agg(row_obj ORDER BY utc_ms ASC), '[]'::JSONB)
    INTO v_rows
    FROM (
        SELECT
            utc_ms,
            jsonb_build_object(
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
            ) AS row_obj
        FROM public.playback_telemetry_v5
        WHERE user_id = v_uid
          AND utc_ms > COALESCE(p_since_utc_ms, 0)
        ORDER BY utc_ms ASC
        LIMIT LEAST(GREATEST(COALESCE(p_limit, 200), 1), 500)
    ) sub;

    RETURN jsonb_build_object('status', 'ok', 'events', v_rows);
END;
$$;

REVOKE ALL ON FUNCTION public.sync_push_telemetry_v5(JSONB) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_push_telemetry_v5(JSONB) TO authenticated;

-- The owner RLS policies above (select/insert/delete where auth.uid() =
-- user_id) are the intended perimeter for direct table access; without these
-- grants they are unreachable dead code. The RPCs remain the client path;
-- UPDATE is deliberately not granted (rows are append-only, corrections
-- come through sync_push_telemetry_v5's idempotent upsert).
GRANT SELECT, INSERT, DELETE ON public.playback_telemetry_v5 TO authenticated;

REVOKE ALL ON FUNCTION public.sync_pull_telemetry_v5(BIGINT, INT) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_pull_telemetry_v5(BIGINT, INT) TO authenticated;

COMMIT;
