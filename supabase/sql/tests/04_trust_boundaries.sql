-- ============================================================================
-- 04_trust_boundaries.sql — Trust Boundary, Privacy & Security Regression Tests
-- Runs inside a rolled-back transaction so it leaves zero test data behind.
-- Covers:
--   1. Revoked device rejected by sync_push_v5 and stop_presence (P2-8)
--   2. Non-owner denied targeted announcements via get_targeted_announcements()
--   3. Low-authority track hint cannot overwrite authority-100 track_index row
--   4. k-anonymous shelf (distinct_listeners >= 3) hides 2-listener tracks
--   5. P3 md5: checksum prefix on wrapped snapshots & user_daily_activity ledger
-- ============================================================================

BEGIN;

DO $$
DECLARE
    v_uid_a       UUID := '00000000-0000-4000-8000-00000000e001'::UUID;
    v_uid_b       UUID := '00000000-0000-4000-8000-00000000e002'::UUID;
    v_dev_admin   TEXT := 'trust-dev-admin';
    v_dev_revoked TEXT := 'trust-dev-revoked';
    v_ann_a       TEXT := 'ann-private-a';
    v_ann_b       TEXT := 'ann-private-b';
    v_res         JSONB;
    v_title_after TEXT;
    v_auth_after  INT;
    v_checksum    TEXT;
    v_daily_cnt   INT;
BEGIN
    INSERT INTO auth.users (id, email)
    VALUES
        (v_uid_a, 'trusta@streamify.local'),
        (v_uid_b, 'trustb@streamify.local')
    ON CONFLICT (id) DO NOTHING;

    INSERT INTO public.profiles (id, email)
    VALUES
        (v_uid_a, 'trusta@streamify.local'),
        (v_uid_b, 'trustb@streamify.local')
    ON CONFLICT (id) DO NOTHING;

    -- ------------------------------------------------------------------------
    -- 1. P2-8: Revoked device rejected by sync_push_v5 and stop_presence
    -- ------------------------------------------------------------------------
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_uid_a::TEXT, 'role', 'authenticated')::TEXT, true);

    v_res := public.record_device_session(v_dev_admin, 'Admin Phone', 'android', '14', 'Pixel', '5.0.0', 500, 'prod');
    IF (v_res->>'status') <> 'OK' THEN
        RAISE EXCEPTION 'record_device_session(admin) failed: %', v_res;
    END IF;

    v_res := public.record_device_session(v_dev_revoked, 'Old Phone', 'android', '13', 'Pixel', '5.0.0', 500, 'prod');
    IF (v_res->>'status') <> 'OK' THEN
        RAISE EXCEPTION 'record_device_session(revoked) failed: %', v_res;
    END IF;

    v_res := public.revoke_device_session(v_dev_revoked, v_dev_admin, 'trust_test_revoke', FALSE);
    IF (v_res->>'status') <> 'OK' THEN
        RAISE EXCEPTION 'revoke_device_session failed: %', v_res;
    END IF;

    v_res := public.sync_push_v5(v_dev_revoked, '[]'::jsonb);
    IF (v_res->>'status') <> 'DEVICE_REVOKED' THEN
        RAISE EXCEPTION 'P2-8 regression: revoked device allowed in sync_push_v5: %', v_res;
    END IF;

    v_res := public.stop_presence(v_dev_revoked);
    IF (v_res->>'status') <> 'DEVICE_REVOKED' THEN
        RAISE EXCEPTION 'P2-8 regression: revoked device allowed in stop_presence: %', v_res;
    END IF;

    -- ------------------------------------------------------------------------
    -- 2. Non-owner denied by get_targeted_announcements()
    -- ------------------------------------------------------------------------
    INSERT INTO public.user_announcements (
        id, user_id, content, start_at_epoch_ms, end_at_epoch_ms, revoked
    ) VALUES
        (v_ann_a, v_uid_a, '{"title":"For A Only","body":"Private A"}'::jsonb, 0, 9999999999999, FALSE),
        (v_ann_b, v_uid_b, '{"title":"For B Only","body":"Private B"}'::jsonb, 0, 9999999999999, FALSE);

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_uid_b::TEXT, 'role', 'authenticated')::TEXT, true);
    v_res := public.get_targeted_announcements();

    IF EXISTS (
        SELECT 1 FROM jsonb_array_elements(v_res) el WHERE el->>'id' = v_ann_a
    ) THEN
        RAISE EXCEPTION 'Announcement isolation regression: user B saw user A announcement: %', v_res;
    END IF;
    IF NOT EXISTS (
        SELECT 1 FROM jsonb_array_elements(v_res) el WHERE el->>'id' = v_ann_b
    ) THEN
        RAISE EXCEPTION 'Announcement delivery regression: user B did not see own announcement: %', v_res;
    END IF;

    -- ------------------------------------------------------------------------
    -- 3. Low-authority track hint cannot overwrite authority-100 row
    -- ------------------------------------------------------------------------
    INSERT INTO public.track_index (id, source, external_id, title, artist_name, metadata_authority)
    VALUES ('yt:auth100_test', 'yt', 'auth100_test', 'Canonical Title', 'Canonical Artist', 100)
    ON CONFLICT (id) DO UPDATE
    SET title = 'Canonical Title', artist_name = 'Canonical Artist', metadata_authority = 100;

    v_res := public.ingest_track_hints(
        jsonb_build_array(
            jsonb_build_object(
                'track_id', 'yt:auth100_test',
                'title', 'Spoofed Client Title',
                'artist_name', 'Spoofed Artist'
            )
        )
    );

    SELECT title, metadata_authority
    INTO v_title_after, v_auth_after
    FROM public.track_index
    WHERE id = 'yt:auth100_test';

    IF v_title_after <> 'Canonical Title' OR v_auth_after <> 100 THEN
        RAISE EXCEPTION 'Authority-100 overwrite regression: title=%, authority=%', v_title_after, v_auth_after;
    END IF;

    -- ------------------------------------------------------------------------
    -- 4. k-anonymous shelf (distinct_listeners >= 3) hides 2-listener track
    -- ------------------------------------------------------------------------
    INSERT INTO public.track_index (
        id, source, external_id, title, artist_name, duration_sec, thumb_url,
        metadata_authority, enrichment_status
    ) VALUES (
        'yt:kanon_2_only', 'yt', 'kanon_2_only', 'K-Anon Test Track', 'Test Artist',
        180, 'https://example.com/thumb.jpg', 100, 'enriched'
    ) ON CONFLICT (id) DO UPDATE SET
        metadata_authority = 100, enrichment_status = 'enriched',
        duration_sec = 180, thumb_url = 'https://example.com/thumb.jpg';

    INSERT INTO public.user_listening_history (
        user_id, client_event_id, track_id, played_at, listened_duration_sec, track_duration_sec, play_counted
    ) VALUES
        (v_uid_a, gen_random_uuid(), 'yt:kanon_2_only', now() - INTERVAL '1 hour', 120, 180, TRUE),
        (v_uid_b, gen_random_uuid(), 'yt:kanon_2_only', now() - INTERVAL '1 hour', 120, 180, TRUE);

    REFRESH MATERIALIZED VIEW public.mv_shelf_community_hits;

    IF EXISTS (
        SELECT 1 FROM public.mv_shelf_community_hits WHERE track_id = 'yt:kanon_2_only'
    ) THEN
        RAISE EXCEPTION 'k-anonymity regression: 2-listener track leaked into mv_shelf_community_hits';
    END IF;

    -- ------------------------------------------------------------------------
    -- 5. P3 md5: checksum prefix & user_daily_activity ledger
    -- ------------------------------------------------------------------------
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_uid_a::TEXT, 'role', 'authenticated')::TEXT, true);
    PERFORM public.heartbeat_presence_v2(
        v_dev_admin, 'Admin Phone', 'android', TRUE, 'yt:auth100_test', 10000, 180000, 1.0::REAL, 80::SMALLINT, 45,
        'library', NULL, 'Canonical Title', 'Canonical Artist', NULL
    );

    v_res := public.compute_wrapped_snapshot('2026-12', TRUE);
    SELECT checksum INTO v_checksum
    FROM public.user_wrapped_snapshots
    WHERE user_id = v_uid_a AND period_key = '2026-12';

    IF v_checksum IS NULL OR left(v_checksum, 4) <> 'md5:' THEN
        RAISE EXCEPTION 'P3 checksum prefix regression: expected md5: prefix, got %', v_checksum;
    END IF;

    SELECT COUNT(*) INTO v_daily_cnt
    FROM public.user_daily_activity
    WHERE user_id = v_uid_a;
    IF v_daily_cnt < 1 THEN
        RAISE EXCEPTION 'Plane C user_daily_activity ledger missing row for active user';
    END IF;
END $$;

ROLLBACK;

SELECT 'Trust boundary & privacy regression tests passed' AS result;
