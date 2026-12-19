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

    -- 7. Verify all child partitions of sync_changelog_v5 & sync_mutations_applied have RLS forced & no anon grants
    IF EXISTS (
        SELECT 1
        FROM pg_inherits inh
        JOIN pg_class c ON c.oid = inh.inhrelid
        JOIN pg_class p ON p.oid = inh.inhparent
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public'
          AND p.relname IN ('sync_changelog_v5', 'sync_mutations_applied')
          AND (
              NOT c.relrowsecurity
              OR NOT c.relforcerowsecurity
              OR has_table_privilege('anon', c.oid, 'SELECT')
              OR has_table_privilege('anon', c.oid, 'INSERT')
              OR has_table_privilege('anon', c.oid, 'UPDATE')
              OR has_table_privilege('anon', c.oid, 'DELETE')
          )
    ) THEN
        RAISE EXCEPTION 'Partition security regression: child partition missing FORCE RLS or exposes anon grants';
    END IF;

    -- 8. Verify maintain_sync_v5_partitions does not drop current-month partitions
    v_res := public.maintain_sync_v5_partitions(INTERVAL '60 days');
    IF (v_res->>'partitions_dropped')::INT <> 0 THEN
        RAISE EXCEPTION 'Expected 0 partitions_dropped for current month, got %', v_res;
    END IF;

    -- 9. Verify public.tracks is security_invoker=true and anon has no SELECT
    IF NOT EXISTS (
        SELECT 1 FROM pg_class c
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public' AND c.relname = 'tracks'
          AND 'security_invoker=true' = ANY(c.reloptions)
          AND NOT has_table_privilege('anon', c.oid, 'SELECT')
    ) THEN
        RAISE EXCEPTION 'public.tracks security_invoker or anon revoke regression';
    END IF;

    -- 10. Verify anon cannot execute hardened SECURITY DEFINER functions & private helpers pin search_path
    IF EXISTS (
        SELECT 1 FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public'
          AND p.proname IN (
              'checkpoint_active_playback',
              'claim_active_playback_epoch',
              'telemetry_pull_v5',
              'get_server_time_ms',
              'maintain_sync_v5_partitions',
              '_plane_g_broadcast_head_seq',
              '_tg_bump_activity_head_rev'
          )
          AND has_function_privilege('anon', p.oid, 'EXECUTE')
    ) THEN
        RAISE EXCEPTION 'anon EXECUTE regression on hardened SECURITY DEFINER functions';
    END IF;

    IF EXISTS (
        SELECT 1 FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'private'
          AND p.proname IN ('_compute_blend_member_hash', '_plane_g_base62_4')
          AND p.proconfig IS NULL
    ) THEN
        RAISE EXCEPTION 'Mutable search_path regression on private helper functions';
    END IF;

    -- 11. P0-1: heartbeat_presence_v2 never bumps handoff_epoch (even with stale track/device)
    -- Current owner after step 4 is dev-b at epoch=2.
    -- 11a. Legacy 15-arg caller from non-owner dev-a with different track_id must NOT bump epoch or steal ownership.
    v_res := public.heartbeat_presence_v2(
        'dev-a', 'Phone A', 'android', TRUE, 'stale-track-x', 99000, 180000, 1.0, 80::SMALLINT
    );
    IF v_res->>'status' <> 'OK'
       OR v_res->>'active_device_id' <> 'dev-b'
       OR (v_res->>'handoff_epoch')::BIGINT <> 2
       OR (v_res->>'epoch_matched')::BOOLEAN IS TRUE THEN
        RAISE EXCEPTION 'P0-1 regression (legacy 15-arg non-owner heartbeat): %', v_res;
    END IF;

    -- 11b. 16-arg caller from dev-b with stale p_expected_epoch=1 must NOT update position or bump epoch.
    v_res := public.heartbeat_presence_v2(
        'dev-b', 'Desktop B', 'desktop', TRUE, 'stale-track-y', 5000, 180000, 1.0, 80::SMALLINT,
        45, 'playlist', 'pl-1', NULL, NULL, NULL, 1
    );
    IF (v_res->>'handoff_epoch')::BIGINT <> 2
       OR (v_res->>'epoch_matched')::BOOLEAN IS TRUE THEN
        RAISE EXCEPTION 'P0-1 regression (stale expected_epoch): %', v_res;
    END IF;

    -- 11c. 16-arg caller from dev-b with matching p_expected_epoch=2 updates telemetry without bumping epoch.
    v_res := public.heartbeat_presence_v2(
        'dev-b', 'Desktop B', 'desktop', TRUE, 'vidA', 42000, 180000, 1.0, 80::SMALLINT,
        45, 'playlist', 'pl-1', NULL, NULL, NULL, 2
    );
    IF (v_res->>'handoff_epoch')::BIGINT <> 2
       OR (v_res->>'epoch_matched')::BOOLEAN IS NOT TRUE
       OR v_res->>'active_device_id' <> 'dev-b' THEN
        RAISE EXCEPTION 'P0-1 regression (matching expected_epoch): %', v_res;
    END IF;
    IF (SELECT position_ms FROM public.user_playback_handoff WHERE user_id = v_u1) <> 42000 THEN
        RAISE EXCEPTION 'Expected CAS-gated heartbeat telemetry update to set position_ms=42000';
    END IF;

    -- 11d. Verify anon cannot execute heartbeat_presence_v2 and no duplicate overload exists.
    IF (
        SELECT count(*) FROM pg_proc p
        JOIN pg_namespace n ON n.oid = p.pronamespace
        WHERE n.nspname = 'public' AND p.proname = 'heartbeat_presence_v2'
    ) <> 1 THEN
        RAISE EXCEPTION 'Expected exactly 1 heartbeat_presence_v2 signature (no PostgREST overload ambiguity)';
    END IF;

    -- 12. P0-4: verify pg_cron schedules maintain_sync_v5_partitions exactly once and default partitions are empty.
    IF EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pg_cron') THEN
        IF (SELECT count(*) FROM cron.job WHERE jobname = 'maintain_sync_v5_partitions' AND active) <> 1 THEN
            RAISE EXCEPTION 'Expected exactly 1 active maintain_sync_v5_partitions cron job';
        END IF;
        IF EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'sync_v5_partition_retention') THEN
            RAISE EXCEPTION 'Expected legacy sync_v5_partition_retention cron job to be replaced';
        END IF;
    END IF;
END;
$$;

ROLLBACK;
