-- ============================================================================
-- Plane G Phase 3 Trust Suite:
--   1. realtime.messages RLS policy (playlist:<uuid> fail-closed + member allow)
--   2. pull_playlist_activity (authz + paging)
--   3. search_collaborator_candidates (owner-only, member/private/self exclusion)
--   4. create_targeted_playlist_invite / get_my_playlist_invites /
--      accept_targeted_playlist_invite / decline_playlist_invite
--   5. get_deleted_collaborative_playlists + report_playlist
-- ============================================================================

BEGIN;

DO $$
DECLARE
    v_owner_id    UUID := gen_random_uuid();
    v_editor_id   UUID := gen_random_uuid();
    v_stranger_id UUID := gen_random_uuid();
    v_private_id  UUID := gen_random_uuid();
    v_playlist_id UUID := gen_random_uuid();
    v_invite_id   UUID;
    v_res         JSONB;
    v_seq1        BIGINT;
    v_policy_cnt  INTEGER;
BEGIN
    -- 1. Verify realtime.messages RLS policy is present (when Supabase realtime schema exists)
    IF to_regclass('realtime.messages') IS NOT NULL THEN
        SELECT COUNT(*) INTO v_policy_cnt
        FROM pg_policies
        WHERE schemaname = 'realtime'
          AND tablename = 'messages'
          AND policyname = 'playlist_collab_realtime_select';

        IF v_policy_cnt <> 1 THEN
            RAISE EXCEPTION 'Expected playlist_collab_realtime_select policy on realtime.messages, found %', v_policy_cnt;
        END IF;
    END IF;

    -- Seed auth.users + profiles + playlist + initial oplog
    INSERT INTO auth.users (id, email)
    VALUES
        (v_owner_id,    'p3_owner_' || v_owner_id || '@test.local'),
        (v_editor_id,   'p3_editor_' || v_editor_id || '@test.local'),
        (v_stranger_id, 'p3_stranger_' || v_stranger_id || '@test.local'),
        (v_private_id,  'p3_private_' || v_private_id || '@test.local');

    INSERT INTO public.profiles (id, email, display_name, is_private)
    VALUES
        (v_owner_id,    'p3_owner_' || v_owner_id || '@test.local',       'Phase3 Owner ' || left(v_owner_id::TEXT, 6), FALSE),
        (v_editor_id,   'p3_editor_' || v_editor_id || '@test.local',     'Phase3 Candidate ' || left(v_editor_id::TEXT, 6), FALSE),
        (v_stranger_id, 'p3_stranger_' || v_stranger_id || '@test.local', 'Phase3 Candidate ' || left(v_stranger_id::TEXT, 6), FALSE),
        (v_private_id,  'p3_private_' || v_private_id || '@test.local',   'Phase3 Candidate Private', TRUE)
    ON CONFLICT (id) DO UPDATE SET display_name = EXCLUDED.display_name, is_private = EXCLUDED.is_private;

    INSERT INTO public.playlists (id, user_id, name, is_collaborative, head_seq, member_count, modified_hlc, modified_by)
    VALUES (v_playlist_id, v_owner_id, 'Phase 3 Collab Test', TRUE, 2, 1, 1000, 'server');

    INSERT INTO public.playlist_oplog (playlist_id, seq, actor_id, op_kind, target_key, payload, occurred_hlc)
    VALUES
        (v_playlist_id, 1, v_owner_id, 'meta_updated', v_playlist_id::TEXT, '{}'::jsonb, 1001),
        (v_playlist_id, 2, v_owner_id, 'track_added', 'vid_p3_1', '{"title":"Track 1"}'::jsonb, 1002);

    -- 2. pull_playlist_activity: stranger forbidden, owner paged
    PERFORM set_config('role', 'authenticated', TRUE);
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_stranger_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_stranger_id::TEXT, TRUE);
    v_res := public.pull_playlist_activity(v_playlist_id, NULL, 10);
    IF v_res->>'status' <> 'FORBIDDEN' THEN
        RAISE EXCEPTION 'Expected FORBIDDEN for stranger on pull_playlist_activity, got %', v_res;
    END IF;

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_owner_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_owner_id::TEXT, TRUE);
    v_res := public.pull_playlist_activity(v_playlist_id, NULL, 1);
    IF v_res->>'status' <> 'OK' OR jsonb_array_length(v_res->'entries') <> 1 OR (v_res->>'has_more')::BOOLEAN IS NOT TRUE THEN
        RAISE EXCEPTION 'Expected paged 1-entry activity with has_more=true, got %', v_res;
    END IF;
    v_seq1 := (v_res->'entries'->0->>'seq')::BIGINT;
    IF v_seq1 <> 2 THEN
        RAISE EXCEPTION 'Expected newest seq=2 first, got %', v_seq1;
    END IF;

    v_res := public.pull_playlist_activity(v_playlist_id, (v_res->>'next_before_seq')::BIGINT, 10);
    IF v_res->>'status' <> 'OK' OR jsonb_array_length(v_res->'entries') <> 1 OR (v_res->>'has_more')::BOOLEAN IS NOT FALSE THEN
        RAISE EXCEPTION 'Expected second page with 1 entry and has_more=false, got %', v_res;
    END IF;

    -- 3. search_collaborator_candidates: stranger rejected, private/self excluded, public candidates returned
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_stranger_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_stranger_id::TEXT, TRUE);
    v_res := public.search_collaborator_candidates(v_playlist_id, 'Phase3 Candidate', 15);
    IF v_res->>'status' <> 'NOT_OWNER' THEN
        RAISE EXCEPTION 'Expected NOT_OWNER for non-owner candidate search, got %', v_res;
    END IF;

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_owner_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_owner_id::TEXT, TRUE);
    v_res := public.search_collaborator_candidates(v_playlist_id, 'Phase3 Candidate', 15);
    IF v_res->>'status' <> 'OK' OR jsonb_array_length(v_res->'candidates') <> 2 THEN
        RAISE EXCEPTION 'Expected exactly 2 non-private candidates (excluding private & self), got %', v_res;
    END IF;

    -- 4. Targeted invite + duplicate rejection + inbox + accept + decline
    v_res := public.create_targeted_playlist_invite(v_playlist_id, v_editor_id, 'editor', 7);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK on create_targeted_playlist_invite, got %', v_res;
    END IF;
    v_invite_id := (v_res->>'invite_id')::UUID;

    v_res := public.create_targeted_playlist_invite(v_playlist_id, v_editor_id, 'editor', 7);
    IF v_res->>'status' <> 'ALREADY_INVITED' THEN
        RAISE EXCEPTION 'Expected ALREADY_INVITED on duplicate targeted invite, got %', v_res;
    END IF;

    -- Candidate should no longer appear in search once pending invite exists
    v_res := public.search_collaborator_candidates(v_playlist_id, 'Phase3 Candidate', 15);
    IF jsonb_array_length(v_res->'candidates') <> 1 THEN
        RAISE EXCEPTION 'Expected invited candidate excluded from search, got %', v_res;
    END IF;

    -- Editor sees invite in inbox and accepts
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_editor_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_editor_id::TEXT, TRUE);
    v_res := public.get_my_playlist_invites();
    IF v_res->>'status' <> 'OK' OR jsonb_array_length(v_res->'invites') <> 1 THEN
        RAISE EXCEPTION 'Expected 1 pending invite for editor, got %', v_res;
    END IF;

    v_res := public.accept_targeted_playlist_invite(v_invite_id);
    IF v_res->>'status' <> 'OK' OR v_res->>'role' <> 'editor' THEN
        RAISE EXCEPTION 'Expected OK/editor on accept_targeted_playlist_invite, got %', v_res;
    END IF;

    -- Stranger gets invited and declines
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_owner_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_owner_id::TEXT, TRUE);
    v_res := public.create_targeted_playlist_invite(v_playlist_id, v_stranger_id, 'viewer', 7);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK on second targeted invite, got %', v_res;
    END IF;
    v_invite_id := (v_res->>'invite_id')::UUID;

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_stranger_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_stranger_id::TEXT, TRUE);
    v_res := public.decline_playlist_invite(v_invite_id);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK on decline_playlist_invite, got %', v_res;
    END IF;

    -- 5. report_playlist validation & persistence
    v_res := public.report_playlist(v_playlist_id, 'bad_reason', 'test');
    IF v_res->>'status' <> 'INVALID_REASON' THEN
        RAISE EXCEPTION 'Expected INVALID_REASON on report_playlist, got %', v_res;
    END IF;

    v_res := public.report_playlist(v_playlist_id, 'spam', 'Test spam report');
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK on report_playlist, got %', v_res;
    END IF;

    -- 6. 30-day trash listing & restore
    RESET ROLE;
    UPDATE public.playlists
    SET deleted = TRUE, deleted_at = now() - INTERVAL '2 days'
    WHERE id = v_playlist_id;
    PERFORM set_config('role', 'authenticated', TRUE);

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_owner_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_owner_id::TEXT, TRUE);
    v_res := public.get_deleted_collaborative_playlists();
    IF v_res->>'status' <> 'OK' OR jsonb_array_length(v_res->'playlists') <> 1 THEN
        RAISE EXCEPTION 'Expected 1 deleted playlist in trash, got %', v_res;
    END IF;

    v_res := public.restore_playlist(v_playlist_id);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK on restore_playlist, got %', v_res;
    END IF;

    v_res := public.get_deleted_collaborative_playlists();
    IF jsonb_array_length(v_res->'playlists') <> 0 THEN
        RAISE EXCEPTION 'Expected 0 deleted playlists after restore, got %', v_res;
    END IF;

    -- 7. Removed member can be searched, re-invited via targeted invite, and re-accepted
    v_res := public.remove_member(v_playlist_id, v_editor_id, FALSE);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK on remove_member, got %', v_res;
    END IF;

    v_res := public.search_collaborator_candidates(v_playlist_id, 'Phase3 Candidate', 15);
    IF jsonb_array_length(v_res->'candidates') < 1 THEN
        RAISE EXCEPTION 'Expected removed member to reappear in search_collaborator_candidates, got %', v_res;
    END IF;

    v_res := public.create_targeted_playlist_invite(v_playlist_id, v_editor_id, 'editor', 7);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK re-inviting removed member, got %', v_res;
    END IF;
    v_invite_id := (v_res->>'invite_id')::UUID;

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_editor_id, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('request.jwt.claim.sub', v_editor_id::TEXT, TRUE);
    v_res := public.accept_targeted_playlist_invite(v_invite_id);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'Expected OK re-accepting targeted invite after removal, got %', v_res;
    END IF;

    -- Statement-level coalescing regression guard (P1-1 / P1-2)
    IF EXISTS (
        SELECT 1 FROM pg_trigger
        WHERE tgname IN (
            'tg_plane_g_broadcast_head_seq',
            'tg_user_listening_daily_bump_rev_ins',
            'tg_user_listening_daily_bump_rev_upd'
        )
          AND (tgtype & 1) <> 0
    ) THEN
        RAISE EXCEPTION 'Expected Plane G / listening rev triggers to remain FOR EACH STATEMENT';
    END IF;
END;
$$;

SELECT 'Plane G Phase 3 fast-follows trust suite passed' AS result;

ROLLBACK;
