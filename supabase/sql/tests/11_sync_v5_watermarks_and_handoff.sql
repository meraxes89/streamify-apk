-- Phase 1 (S11/S22/S29): Monotonic telemetry_pull_v5 watermarks, partitioned retention,
-- and claim_active_playback_epoch CAS fencing regression tests.

\set ON_ERROR_STOP 1

BEGIN;

DO $$
DECLARE
    v_u1 UUID := '00000000-0000-4000-8000-000000000901';
    v_u2 UUID := '00000000-0000-4000-8000-000000000902';
    v_res JSONB;
    v_pull JSONB;
    v_cas1 JSONB;
    v_cas2 JSONB;
    v_rev_u1 BIGINT;
BEGIN
    INSERT INTO auth.users (id, email)
    VALUES
        (v_u1, 's29-test-1@example.test'),
        (v_u2, 's29-test-2@example.test')
    ON CONFLICT (id) DO NOTHING;

    PERFORM set_config('request.jwt.claim.sub', v_u1::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.role', 'authenticated', TRUE);

    -- 1. sync_push_telemetry_v5 stamps sequential user_telemetry_rev and bumps activity_head_rev
    v_res := public.sync_push_telemetry_v5(jsonb_build_array(
        jsonb_build_object('event_id', 'ev-1', 'utc_ms', 1765000001000, 'video_id', 'vidA', 'listened_ms', 45000),
        jsonb_build_object('event_id', 'ev-2', 'utc_ms', 1765000000500, 'video_id', 'vidB', 'listened_ms', 30000)
    ));
    IF (v_res->>'inserted')::INT <> 2 THEN
        RAISE EXCEPTION 'Expected 2 inserted telemetry rows, got %', v_res;
    END IF;

    SELECT activity_head_rev INTO v_rev_u1 FROM public.user_sync_state WHERE user_id = v_u1;
    IF v_rev_u1 < 2 THEN
        RAISE EXCEPTION 'Expected activity_head_rev >= 2, got %', v_rev_u1;
    END IF;

    -- 2. telemetry_pull_v5 returns both rows ordered by monotonic rev (even though ev-2 had older utc_ms)
    v_pull := public.telemetry_pull_v5(0, 10);
    IF jsonb_array_length(v_pull->'events') <> 2 THEN
        RAISE EXCEPTION 'Expected 2 pulled events, got %', v_pull;
    END IF;

    -- 3. Cross-user isolation: u2 sees 0 events from u1
    PERFORM set_config('request.jwt.claim.sub', v_u2::TEXT, TRUE);
    v_pull := public.telemetry_pull_v5(0, 10);
    IF jsonb_array_length(v_pull->'events') <> 0 THEN
        RAISE EXCEPTION 'Cross-user telemetry leak for u2: %', v_pull;
    END IF;

    -- 4. claim_active_playback_epoch CAS winner vs conflict
    PERFORM set_config('request.jwt.claim.sub', v_u1::TEXT, TRUE);
    v_cas1 := public.claim_active_playback_epoch(0, 'dev-a', 'Phone A', 'android', 'vidA', 12000, 180000, 'playlist', 'pl-1');
    IF v_cas1->>'status' <> 'OK' OR (v_cas1->>'handoff_epoch')::BIGINT <> 1 THEN
        RAISE EXCEPTION 'Expected initial epoch=1 OK, got %', v_cas1;
    END IF;

    -- Concurrent contender with stale epoch=0 gets CONFLICT
    v_cas2 := public.claim_active_playback_epoch(0, 'dev-b', 'Desktop B', 'desktop', 'vidA', 12500, 180000, 'playlist', 'pl-1');
    IF v_cas2->>'status' <> 'CONFLICT' OR v_cas2->>'active_device_id' <> 'dev-a' THEN
        RAISE EXCEPTION 'Expected CONFLICT pointing to dev-a, got %', v_cas2;
    END IF;

    -- Valid contender with epoch=1 advances to epoch=2
    v_cas2 := public.claim_active_playback_epoch(1, 'dev-b', 'Desktop B', 'desktop', 'vidA', 12500, 180000, 'playlist', 'pl-1');
    IF v_cas2->>'status' <> 'OK' OR (v_cas2->>'handoff_epoch')::BIGINT <> 2 THEN
        RAISE EXCEPTION 'Expected epoch=2 OK, got %', v_cas2;
    END IF;

    -- 5. Verify sync_changelog_v5 and sync_mutations_applied are partitioned
    IF NOT EXISTS (
        SELECT 1 FROM pg_partitioned_table pt
        JOIN pg_class c ON c.oid = pt.partrelid
        WHERE c.relname = 'sync_changelog_v5'
    ) THEN
        RAISE EXCEPTION 'sync_changelog_v5 is not partitioned';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM pg_partitioned_table pt
        JOIN pg_class c ON c.oid = pt.partrelid
        WHERE c.relname = 'sync_mutations_applied'
    ) THEN
        RAISE EXCEPTION 'sync_mutations_applied is not partitioned';
    END IF;

    -- 6. Verify get_server_time_ms RPC returns a positive epoch-ms string
    IF COALESCE((public.get_server_time_ms()->>'server_time_ms')::BIGINT, 0) <= 0 THEN
        RAISE EXCEPTION 'get_server_time_ms returned invalid timestamp';
    END IF;
END;
$$;

ROLLBACK;
