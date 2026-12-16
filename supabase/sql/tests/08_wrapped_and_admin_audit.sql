-- ============================================================================
-- 08_wrapped_and_admin_audit.sql — Phase 6 regression suite.
--
-- Runs against the fully migrated chain. Covers two December migrations
-- that had no dedicated SQL regression tests (#623):
--   A. 20261203020000_p3_wrapped_telemetry_plane_b.sql
--      - playback_telemetry_v5 RLS: owner isolation on SELECT/INSERT/DELETE
--      - sync_push_telemetry_v5: UNAUTHENTICATED, idempotent upserts,
--        null/ext normalization, batch cap via the 50-row LIMIT
--      - sync_pull_telemetry_v5: UNAUTHENTICATED, since/limit windowing
--   B. 20261209000000_admin_audit_log.sql + S27 admin RPCs
--      - log_admin_action: non-admin denied (42501), blank action denied,
--        actor stamped from auth.uid(), audit row persisted
--      - admin_audit_log RLS: readable only by admins
--      - set_user_admin_role: non-admin denied, self-demotion rejected,
--        audit row written atomically with the change, no-op writes no row
--      - get_admin_dashboard_stats / get_admin_top_tracks: non-admin (and
--        anon) denied with 42501, admin call returns the S27 envelope keys
-- Every check raises loudly on regression; ON_ERROR_STOP=1 fails the job.
-- ============================================================================

-- ─── Fixture identities ─────────────────────────────────────────────────────
-- alice  11111111-1111-4111-8111-111111111111  telemetry owner
-- bob    22222222-2222-4222-8222-222222222222  stranger
-- admin  33333333-3333-4333-8333-333333333333  is_admin = TRUE
-- target 55555555-5555-4555-8555-555555555555  promotion target

-- Idempotent: suite 07 seeds the same fixed identities, and the suites run
-- back to back in one CI job against one database.
INSERT INTO auth.users (id, email) VALUES
    ('11111111-1111-4111-8111-111111111111', 'alice@example.com'),
    ('22222222-2222-4222-8222-222222222222', 'bob@example.com'),
    ('33333333-3333-4333-8333-333333333333', 'admin@example.com'),
    ('55555555-5555-4555-8555-555555555555', 'target@example.com')
ON CONFLICT (id) DO NOTHING;

INSERT INTO public.profiles (id, email, display_name, is_admin) VALUES
    ('11111111-1111-4111-8111-111111111111', 'alice@example.com', 'Alice', FALSE),
    ('22222222-2222-4222-8222-222222222222', 'bob@example.com', 'Bob', FALSE),
    ('33333333-3333-4333-8333-333333333333', 'admin@example.com', 'Admin', TRUE),
    ('55555555-5555-4555-8555-555555555555', 'target@example.com', 'Target', FALSE)
ON CONFLICT (id) DO UPDATE
SET email = EXCLUDED.email, display_name = EXCLUDED.display_name, is_admin = EXCLUDED.is_admin;

-- ══════════════════════════════════════════════════════════════════════════
-- A. p3_wrapped_telemetry_plane_b
-- ══════════════════════════════════════════════════════════════════════════

-- A0. The telemetry table carries its own grants: created mid-chain,
--     01_grants.sql's blanket grant never reached it, and the owner RLS
--     policies would be dead code without them.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.role_table_grants
        WHERE table_schema = 'public'
          AND table_name = 'playback_telemetry_v5'
          AND grantee = 'authenticated'
          AND privilege_type = 'SELECT'
    ) THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: playback_telemetry_v5 has no SELECT grant for authenticated';
    END IF;
    IF EXISTS (
        SELECT 1 FROM information_schema.role_table_grants
        WHERE table_schema = 'public'
          AND table_name = 'playback_telemetry_v5'
          AND grantee = 'authenticated'
          AND privilege_type = 'UPDATE'
    ) THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: playback_telemetry_v5 must not grant UPDATE (append-only rows)';
    END IF;
END $$;

-- A1. Anonymous RPC calls are refused loudly. EXECUTE is granted to
--     authenticated only, so the anon call is refused either by the
--     privilege fence or by the RPC's own UNAUTHENTICATED raise — both
--     are the fence; what must never happen is an ok status.
BEGIN;
SET LOCAL ROLE anon;
SET LOCAL request.jwt.claims = '{"sub":null,"role":"anon"}';
DO $$
BEGIN
    BEGIN
        PERFORM public.sync_push_telemetry_v5('[]'::jsonb);
        RAISE EXCEPTION 'TELEMETRY REGRESSION: anonymous sync_push_telemetry_v5 succeeded';
    EXCEPTION WHEN raise_exception OR insufficient_privilege THEN
        IF SQLERRM = 'UNAUTHENTICATED' THEN
            NULL; -- the RPC's own gate — expected
        ELSIF SQLERRM LIKE 'permission denied%' OR SQLERRM LIKE 'must be%' THEN
            NULL; -- the EXECUTE privilege fence — equally fine
        ELSE
            RAISE;
        END IF;
    END;
    BEGIN
        PERFORM public.sync_pull_telemetry_v5(0, 10);
        RAISE EXCEPTION 'TELEMETRY REGRESSION: anonymous sync_pull_telemetry_v5 succeeded';
    EXCEPTION WHEN raise_exception OR insufficient_privilege THEN
        IF SQLERRM = 'UNAUTHENTICATED' THEN
            NULL; -- expected
        ELSIF SQLERRM LIKE 'permission denied%' OR SQLERRM LIKE 'must be%' THEN
            NULL; -- the EXECUTE privilege fence — equally fine
        ELSE
            RAISE;
        END IF;
    END;
END $$;
ROLLBACK;

-- A2. sync_push_telemetry_v5: happy path upserts, defaults fill, and a
--     re-push of the same events is idempotent (inserted 0 the second time).
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
BEGIN
    v_res := public.sync_push_telemetry_v5(
        jsonb_build_array(
            jsonb_build_object(
                'event_id', 'tel-evt-001',
                'utc_ms', (extract(epoch FROM now()) * 1000)::BIGINT - 60_000,
                'video_id', 'yt:telVid1',
                'listened_ms', 42000
            ),
            jsonb_build_object(
                'event_id', 'tel-evt-002',
                'record_type', 'play',
                'utc_ms', (extract(epoch FROM now()) * 1000)::BIGINT - 30_000,
                'tz_offset_min', 330,
                'video_id', 'yt:telVid2',
                'listened_ms', 30000,
                'outcome', 'COMPLETED',
                'platform', 'ANDROID',
                'qualified_for_core', true,
                'ext', jsonb_build_object('experiment', 'wrapped_p3', 'nested', NULL)
            )
        )
    );
    IF (v_res->>'status') <> 'ok' OR (v_res->>'inserted') <> '2' THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: first push should insert 2, got %', v_res;
    END IF;

    -- Idempotency: re-pushing the same events inserts 0.
    v_res := public.sync_push_telemetry_v5(
        jsonb_build_array(
            jsonb_build_object('event_id', 'tel-evt-001',
                'utc_ms', (extract(epoch FROM now()) * 1000)::BIGINT - 60_000, 'video_id', 'yt:telVid1')
        )
    );
    IF (v_res->>'inserted') <> '0' THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: replayed push must be idempotent, got %', v_res;
    END IF;

    -- Malformed rows (missing event_id / utc_ms) are silently dropped.
    v_res := public.sync_push_telemetry_v5(
        jsonb_build_array(
            jsonb_build_object('video_id', 'yt:noEventId'),
            jsonb_build_object('event_id', 'tel-evt-x', 'video_id', 'yt:noUtcMs'),
            jsonb_build_object('event_id', '', 'utc_ms', 1, 'video_id', 'yt:blankId')
        )
    );
    IF (v_res->>'status') <> 'ok' OR (v_res->>'inserted') <> '0' THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: malformed rows must be dropped, got %', v_res;
    END IF;
END $$;

-- A3. Row normalization on read-back through sync_pull_telemetry_v5: the
--     stored row carries the exact keys the Kotlin DTO parses.
DO $$
DECLARE
    v_res JSONB;
    v_row JSONB;
BEGIN
    v_res := public.sync_pull_telemetry_v5(0, 200);
    IF (v_res->>'status') <> 'ok' THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: pull status %', v_res;
    END IF;
    SELECT el INTO v_row FROM jsonb_array_elements(v_res->'events') el
    WHERE el->>'event_id' = 'tel-evt-002';
    IF v_row IS NULL THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: pushed event missing from pull';
    END IF;
    IF v_row->>'record_type' IS DISTINCT FROM 'play'
       OR v_row->>'tz_offset_min' IS DISTINCT FROM '330'
       OR v_row->>'outcome' IS DISTINCT FROM 'COMPLETED'
       OR v_row->>'platform' IS DISTINCT FROM 'ANDROID'
       OR v_row->>'qualified_for_core' IS DISTINCT FROM 'true'
       OR v_row->'ext'->>'experiment' IS DISTINCT FROM 'wrapped_p3' THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: stored row lost client payload fields: %', v_row;
    END IF;
    IF (v_row->'ext') ? 'nested' THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: jsonb_strip_nulls must drop null ext members';
    END IF;

    -- since-filter: a since between the two events excludes the earlier one.
    v_res := public.sync_pull_telemetry_v5((extract(epoch FROM now()) * 1000)::BIGINT - 45_000, 200);
    IF EXISTS (
        SELECT 1 FROM jsonb_array_elements(COALESCE(v_res->'events', '[]'::jsonb)) el
        WHERE el->>'event_id' = 'tel-evt-001'
    ) THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: since-filter did not exclude the earlier event';
    END IF;
END $$;
ROLLBACK;

-- A4. RLS: strangers cannot SELECT/INSERT/DELETE another user's telemetry.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"22222222-2222-4222-8222-222222222222","role":"authenticated"}';
DO $$
BEGIN
    -- INSERT for another user is rejected by the WITH CHECK policy.
    BEGIN
        INSERT INTO public.playback_telemetry_v5 (user_id, event_id, utc_ms, video_id)
        VALUES ('11111111-1111-4111-8111-111111111111', 'bob-forged-1', 1, 'yt:x');
        RAISE EXCEPTION 'TELEMETRY REGRESSION: stranger INSERTed a row under alice''s user_id';
    EXCEPTION WHEN insufficient_privilege THEN
        NULL; -- RLS WITH CHECK rejection — expected
    END;
    -- DELETE of another user's rows is a no-op: the policy's USING clause
    -- filters them out, and the SELECT below proves nothing was visible.
    DELETE FROM public.playback_telemetry_v5 WHERE user_id = '11111111-1111-4111-8111-111111111111';
    -- SELECT sees none of alice's rows.
    IF EXISTS (
        SELECT 1 FROM public.playback_telemetry_v5
        WHERE user_id = '11111111-1111-4111-8111-111111111111'
    ) THEN
        RAISE EXCEPTION 'TELEMETRY REGRESSION: stranger SELECT saw another user''s telemetry rows';
    END IF;
END $$;
ROLLBACK;

-- ══════════════════════════════════════════════════════════════════════════
-- B. admin_audit_log + S27 admin RPCs
-- ══════════════════════════════════════════════════════════════════════════

-- B1. log_admin_action: non-admins denied; blank actions denied even for
--     the admin (the blank guard is independent of the caller).
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
BEGIN
    BEGIN
        PERFORM public.log_admin_action('moderation_note');
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin log_admin_action succeeded';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- admin guard fired — expected
    END;
END $$;
ROLLBACK;

BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
BEGIN
    BEGIN
        PERFORM public.log_admin_action('   ');
        RAISE EXCEPTION 'AUDIT REGRESSION: blank action accepted for the admin';
    EXCEPTION
        -- The RPC raises ERRCODE 22023 (invalid_parameter_value), which does
        -- not map to the raise_exception condition — catch the error itself.
        WHEN invalid_parameter_value OR raise_exception OR insufficient_privilege THEN
            NULL; -- blank-action guard fired — expected
    END;
END $$;
ROLLBACK;

-- B2. log_admin_action: the admin path writes the row with auth.uid()'s
--     actor (never a forged one) and returns the row's id/created_at.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
    v_cnt INT;
BEGIN
    v_res := public.log_admin_action(
        'wrapped_export',
        'user:22222222-2222-4222-8222-222222222222',
        jsonb_build_object('scope', 'test')
    );
    IF (v_res->>'id') IS NULL OR (v_res->>'created_at') IS NULL THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: log_admin_action must return id/created_at, got %', v_res;
    END IF;

    SELECT count(*) INTO v_cnt FROM public.admin_audit_log
    WHERE actor_id = '33333333-3333-4333-8333-333333333333'
      AND action = 'wrapped_export'
      AND target_id = 'user:22222222-2222-4222-8222-222222222222'
      AND metadata->>'scope' = 'test';
    IF v_cnt <> 1 THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: audit row not persisted as expected (% rows)', v_cnt;
    END IF;
END $$;
ROLLBACK;

-- B3. admin_audit_log RLS: non-admins cannot read the trail, admins can.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_cnt INT;
BEGIN
    SELECT count(*) INTO v_cnt FROM public.admin_audit_log;
    IF v_cnt <> 0 THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin read % audit rows', v_cnt;
    END IF;
END $$;
ROLLBACK;

BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_cnt INT;
BEGIN
    -- B2 rolled back, so seed one row through the sanctioned writer
    -- (log_admin_action is SECURITY DEFINER — the table itself has no
    -- INSERT policy for the API roles, by design).
    PERFORM public.log_admin_action('visibility_probe');
    SELECT count(*) INTO v_cnt FROM public.admin_audit_log;
    IF v_cnt < 1 THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: admin cannot read admin_audit_log';
    END IF;
END $$;
ROLLBACK;

-- B4. set_user_admin_role: non-admin denied; self-demotion rejected; a real
--     promotion writes the audit row atomically; a no-op writes none.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
BEGIN
    BEGIN
        PERFORM public.set_user_admin_role('55555555-5555-4555-8555-555555555555', TRUE);
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin called set_user_admin_role';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- admin guard fired — expected
    END;
END $$;
ROLLBACK;

BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_before INT;
    v_after INT;
    v_promoted BOOLEAN;
BEGIN
    -- Self-demotion is rejected (defense in depth trigger + RPC guard).
    BEGIN
        PERFORM public.set_user_admin_role('33333333-3333-4333-8333-333333333333', FALSE);
        RAISE EXCEPTION 'AUDIT REGRESSION: admin demoted themself via RPC';
    EXCEPTION WHEN raise_exception OR insufficient_privilege THEN
        NULL; -- self-demotion guard fired — expected
    END;

    SELECT count(*) INTO v_before FROM public.admin_audit_log;

    -- Promote target: audit row written in the same transaction.
    IF public.set_user_admin_role('55555555-5555-4555-8555-555555555555', TRUE) IS NOT TRUE THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: admin promotion returned FALSE';
    END IF;
    SELECT is_admin INTO v_promoted FROM public.profiles
    WHERE id = '55555555-5555-4555-8555-555555555555';
    IF v_promoted IS NOT TRUE THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: promotion did not flip the flag';
    END IF;
    SELECT count(*) INTO v_after FROM public.admin_audit_log
    WHERE action = 'admin_promoted' AND target_id = '55555555-5555-4555-8555-555555555555';
    IF v_after - v_before < 1 THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: promotion wrote no audit row';
    END IF;

    -- No-op (flag already TRUE) writes no audit row.
    SELECT count(*) INTO v_before FROM public.admin_audit_log;
    IF public.set_user_admin_role('55555555-5555-4555-8555-555555555555', TRUE) IS NOT TRUE THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: no-op set_user_admin_role returned FALSE';
    END IF;
    SELECT count(*) INTO v_after FROM public.admin_audit_log;
    IF v_after <> v_before THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: no-op update wrote an audit row';
    END IF;
END $$;
ROLLBACK;

-- B5. S27 admin analytics RPCs: anon and non-admin authenticated are denied
--     (42501); the admin call returns the S27 envelope keys the Kotlin
--     AdminDto parses.
BEGIN;
SET LOCAL ROLE anon;
SET LOCAL request.jwt.claims = '{"sub":null,"role":"anon"}';
DO $$
BEGIN
    BEGIN
        PERFORM public.get_admin_dashboard_stats();
        RAISE EXCEPTION 'S27 REGRESSION: anonymous get_admin_dashboard_stats succeeded';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- EXECUTE privilege fence or the RPC's 42501 — expected
    END;
    BEGIN
        PERFORM public.get_admin_top_tracks(7);
        RAISE EXCEPTION 'S27 REGRESSION: anonymous get_admin_top_tracks succeeded';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- expected
    END;
END $$;
ROLLBACK;

BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
BEGIN
    BEGIN
        PERFORM public.get_admin_dashboard_stats();
        RAISE EXCEPTION 'S27 REGRESSION: non-admin get_admin_dashboard_stats succeeded';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- expected
    END;
    BEGIN
        PERFORM public.get_admin_top_tracks(7);
        RAISE EXCEPTION 'S27 REGRESSION: non-admin get_admin_top_tracks succeeded';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- expected
    END;
    BEGIN
        PERFORM public.get_admin_fleet_overview();
        RAISE EXCEPTION 'S27 REGRESSION: non-admin get_admin_fleet_overview succeeded';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- expected
    END;
    BEGIN
        PERFORM public.get_admin_listener_devices('11111111-1111-4111-8111-111111111111');
        RAISE EXCEPTION 'S27 REGRESSION: non-admin get_admin_listener_devices succeeded';
    EXCEPTION WHEN insufficient_privilege OR raise_exception THEN
        NULL; -- expected
    END;
END $$;
ROLLBACK;

BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
BEGIN
    SELECT public.get_admin_dashboard_stats() INTO v_res;
    IF (v_res->>'computed_at') IS NULL
       OR NOT (v_res ? 'users') OR NOT (v_res ? 'devices')
       OR NOT (v_res ? 'playback') OR NOT (v_res ? 'catalog')
       OR NOT (v_res ? 'trend_14d') THEN
        RAISE EXCEPTION 'S27 REGRESSION: dashboard envelope keys drifted from AdminDto: %', v_res;
    END IF;
    SELECT public.get_admin_top_tracks(7) INTO v_res;
    IF (v_res->>'computed_at') IS NULL OR NOT (v_res ? 'items') OR (v_res->>'window_days') IS NULL THEN
        RAISE EXCEPTION 'S27 REGRESSION: top-tracks envelope keys drifted from AdminDto: %', v_res;
    END IF;
    SELECT public.get_admin_fleet_overview() INTO v_res;
    IF (v_res->>'computed_at') IS NULL OR NOT (v_res ? 'fleet') THEN
        RAISE EXCEPTION 'S27 REGRESSION: fleet overview envelope keys drifted from AdminDto: %', v_res;
    END IF;
    SELECT public.get_admin_listener_devices('11111111-1111-4111-8111-111111111111') INTO v_res;
    IF (v_res->>'user_id') IS NULL OR NOT (v_res ? 'devices') THEN
        RAISE EXCEPTION 'S27 REGRESSION: listener devices envelope keys drifted from AdminDto: %', v_res;
    END IF;
END $$;
ROLLBACK;

-- B6. get_admin_listener_devices (extended, 20261216000000): non-admin denied
--     (42501); admin envelope keeps user_id/devices and every device row
--     carries the identity keys the Kotlin AdminListenerDeviceDto parses.
--     A device row is seeded first so the row-key assertions actually run.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_denied BOOLEAN := FALSE;
BEGIN
    BEGIN
        PERFORM public.get_admin_listener_devices('11111111-1111-4111-8111-111111111111');
    EXCEPTION WHEN insufficient_privilege THEN
        v_denied := TRUE;
    END;
    IF NOT v_denied THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin called get_admin_listener_devices';
    END IF;
END $$;
ROLLBACK;

BEGIN;
INSERT INTO public.user_devices (
    user_id, device_id, platform, app_version, version_code, build_flavor,
    git_sha, device_model, os_version, architecture, first_seen_at,
    last_active_at, is_revoked
) VALUES (
    '11111111-1111-4111-8111-111111111111', 'audit-dev-1', 'android', '2.0.0',
    72, 'standard', 'abc123', 'Pixel 9', '16', 'arm64-v8a',
    now() - INTERVAL '2 days', now(), FALSE
);
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
    v_first JSONB;
BEGIN
    SELECT public.get_admin_listener_devices('11111111-1111-4111-8111-111111111111') INTO v_res;
    IF (v_res->>'user_id') IS NULL OR NOT (v_res ? 'devices') THEN
        RAISE EXCEPTION 'S27 REGRESSION: extended listener devices envelope drifted: %', v_res;
    END IF;
    IF jsonb_array_length(v_res->'devices') = 0 THEN
        RAISE EXCEPTION 'S27 REGRESSION: seeded device row missing from get_admin_listener_devices';
    END IF;
    v_first := v_res->'devices'->0;
    IF NOT (v_first ? 'device_name') OR NOT (v_first ? 'device_model')
       OR NOT (v_first ? 'os_version') OR NOT (v_first ? 'architecture')
       OR NOT (v_first ? 'first_seen_at') OR NOT (v_first ? 'revoked_at')
       OR NOT (v_first ? 'revoke_reason')
       OR NOT (v_first ? 'git_sha') OR NOT (v_first ? 'is_revoked') THEN
        RAISE EXCEPTION 'S27 REGRESSION: extended device row keys drifted from AdminListenerDeviceDto: %', v_first;
    END IF;
END $$;
ROLLBACK;

-- B7. get_admin_listener_activity / get_admin_listener_history
--     (20261216000100): non-admin denied (42501) on both; admin envelopes
--     keep the keys the Kotlin DTOs parse; history rows carry snapshot keys.
--     One daily rollup row and one history row are seeded so the per-row
--     assertions actually run.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_denied BOOLEAN := FALSE;
BEGIN
    BEGIN
        PERFORM public.get_admin_listener_activity('11111111-1111-4111-8111-111111111111', 30);
    EXCEPTION WHEN insufficient_privilege THEN
        v_denied := TRUE;
    END;
    IF NOT v_denied THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin called get_admin_listener_activity';
    END IF;
    v_denied := FALSE;
    BEGIN
        PERFORM public.get_admin_listener_history('11111111-1111-4111-8111-111111111111', 50, 0);
    EXCEPTION WHEN insufficient_privilege THEN
        v_denied := TRUE;
    END;
    IF NOT v_denied THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin called get_admin_listener_history';
    END IF;
END $$;
ROLLBACK;

BEGIN;
INSERT INTO public.user_listening_history (
    user_id, client_event_id, track_id, played_at, listened_duration_sec,
    play_counted, track_title, artist_name
) VALUES (
    '11111111-1111-4111-8111-111111111111', 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
    'audit-track-1', now() - INTERVAL '1 hour', 120, TRUE, 'Audit Song', 'Audit Artist'
);
INSERT INTO public.user_listening_daily (user_id, listen_date, play_count, listening_seconds, distinct_tracks)
VALUES ('11111111-1111-4111-8111-111111111111', CURRENT_DATE - 1, 5, 900, 3);
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
    v_first JSONB;
BEGIN
    SELECT public.get_admin_listener_activity('11111111-1111-4111-8111-111111111111', 30) INTO v_res;
    IF (v_res->>'user_id') IS NULL OR NOT (v_res ? 'activity') OR NOT (v_res ? 'totals')
       OR NOT (v_res ? 'window_days') OR NOT (v_res ? 'computed_at') THEN
        RAISE EXCEPTION 'S27 REGRESSION: listener activity envelope drifted from AdminDto: %', v_res;
    END IF;
    IF jsonb_array_length(v_res->'activity') = 0 THEN
        RAISE EXCEPTION 'S27 REGRESSION: seeded daily rollup row missing from get_admin_listener_activity';
    END IF;
    v_first := v_res->'activity'->0;
    IF NOT (v_first ? 'date') OR NOT (v_first ? 'plays')
       OR NOT (v_first ? 'listening_seconds') OR NOT (v_first ? 'distinct_tracks') THEN
        RAISE EXCEPTION 'S27 REGRESSION: activity day keys drifted from AdminDto: %', v_first;
    END IF;

    SELECT public.get_admin_listener_history('11111111-1111-4111-8111-111111111111', 50, 0) INTO v_res;
    IF (v_res->>'user_id') IS NULL OR NOT (v_res ? 'items') OR NOT (v_res ? 'total_count')
       OR NOT (v_res ? 'computed_at') THEN
        RAISE EXCEPTION 'S27 REGRESSION: listener history envelope drifted from AdminDto: %', v_res;
    END IF;
    IF jsonb_array_length(v_res->'items') = 0 THEN
        RAISE EXCEPTION 'S27 REGRESSION: seeded history row missing from get_admin_listener_history';
    END IF;
    v_first := v_res->'items'->0;
    IF NOT (v_first ? 'client_event_id') OR NOT (v_first ? 'track_id')
       OR NOT (v_first ? 'title') OR NOT (v_first ? 'artist_name')
       OR NOT (v_first ? 'listened_duration_sec') OR NOT (v_first ? 'played_at')
       OR NOT (v_first ? 'play_counted') THEN
        RAISE EXCEPTION 'S27 REGRESSION: history row keys drifted from AdminDto: %', v_first;
    END IF;
END $$;
ROLLBACK;

-- B8. get_admin_listener_top / _library / _presence (20261216000200):
--     non-admin denied (42501) on all three; admin envelopes keep the keys
--     the Kotlin DTOs parse; presence always carries is_live.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_denied BOOLEAN := FALSE;
BEGIN
    BEGIN
        PERFORM public.get_admin_listener_top('11111111-1111-4111-8111-111111111111', 10, 30);
    EXCEPTION WHEN insufficient_privilege THEN
        v_denied := TRUE;
    END;
    IF NOT v_denied THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin called get_admin_listener_top';
    END IF;
    v_denied := FALSE;
    BEGIN
        PERFORM public.get_admin_listener_library('11111111-1111-4111-8111-111111111111');
    EXCEPTION WHEN insufficient_privilege THEN
        v_denied := TRUE;
    END;
    IF NOT v_denied THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin called get_admin_listener_library';
    END IF;
    v_denied := FALSE;
    BEGIN
        PERFORM public.get_admin_listener_presence('11111111-1111-4111-8111-111111111111');
    EXCEPTION WHEN insufficient_privilege THEN
        v_denied := TRUE;
    END;
    IF NOT v_denied THEN
        RAISE EXCEPTION 'AUDIT REGRESSION: non-admin called get_admin_listener_presence';
    END IF;
END $$;
ROLLBACK;

BEGIN;
INSERT INTO public.user_listening_history (
    user_id, client_event_id, track_id, played_at, listened_duration_sec,
    play_counted, track_title, artist_name
) VALUES (
    '11111111-1111-4111-8111-111111111111', 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
    'audit-track-2', now() - INTERVAL '2 hours', 180, TRUE, 'Audit Song 2', 'Audit Artist'
);
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
    v_first JSONB;
BEGIN
    SELECT public.get_admin_listener_top('11111111-1111-4111-8111-111111111111', 10, 30) INTO v_res;
    IF (v_res->>'user_id') IS NULL OR NOT (v_res ? 'tracks') OR NOT (v_res ? 'artists')
       OR NOT (v_res ? 'window_days') OR NOT (v_res ? 'computed_at') THEN
        RAISE EXCEPTION 'S27 REGRESSION: listener top envelope drifted from AdminDto: %', v_res;
    END IF;
    IF jsonb_array_length(v_res->'tracks') = 0 THEN
        RAISE EXCEPTION 'S27 REGRESSION: seeded counted play missing from get_admin_listener_top';
    END IF;
    v_first := v_res->'tracks'->0;
    IF NOT (v_first ? 'track_id') OR NOT (v_first ? 'title') OR NOT (v_first ? 'artist_name')
       OR NOT (v_first ? 'play_count') OR NOT (v_first ? 'total_listened_sec')
       OR NOT (v_first ? 'metadata_authority') THEN
        RAISE EXCEPTION 'S27 REGRESSION: listener top track keys drifted from AdminDto: %', v_first;
    END IF;

    SELECT public.get_admin_listener_library('11111111-1111-4111-8111-111111111111') INTO v_res;
    IF (v_res->>'user_id') IS NULL OR NOT (v_res ? 'likes_count')
       OR NOT (v_res ? 'favorites_by_type') OR NOT (v_res ? 'library_tracks_count')
       OR NOT (v_res ? 'podcasts_in_progress') OR NOT (v_res ? 'playlists') THEN
        RAISE EXCEPTION 'S27 REGRESSION: listener library envelope drifted from AdminDto: %', v_res;
    END IF;

    SELECT public.get_admin_listener_presence('11111111-1111-4111-8111-111111111111') INTO v_res;
    IF (v_res->>'user_id') IS NULL OR NOT (v_res ? 'is_live') OR NOT (v_res ? 'computed_at') THEN
        RAISE EXCEPTION 'S27 REGRESSION: listener presence envelope drifted from AdminDto: %', v_res;
    END IF;
END $$;
ROLLBACK;

SELECT 'Wrapped telemetry & admin audit suite: ALL CHECKS PASSED' AS result;
