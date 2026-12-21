-- ============================================================================
-- Plane H: Hybrid Targeted Blend Invites SQL Regression Suite
-- ============================================================================
BEGIN;

SELECT set_config('request.jwt.claims', jsonb_build_object('sub', '00000000-0000-0000-0000-0000000000b1', 'role', 'authenticated')::TEXT, TRUE);

DO $$
DECLARE
    v_u1    UUID := '00000000-0000-0000-0000-0000000000b1';
    v_u2    UUID := '00000000-0000-0000-0000-0000000000b2';
    v_u3    UUID := '00000000-0000-0000-0000-0000000000b3';
    v_u4    UUID := '00000000-0000-0000-0000-0000000000b4';
    v_u5    UUID := '00000000-0000-0000-0000-0000000000b5';
    v_u6    UUID := '00000000-0000-0000-0000-0000000000b6';
    v_extra UUID;
    v_res   JSONB;
    v_pl1   UUID;
    v_pl2   UUID;
    v_inv1  UUID;
    v_inv2  UUID;
    v_link  JSONB;
    i       INTEGER;
BEGIN
    INSERT INTO auth.users (id, email)
    VALUES
        (v_u1, 'b1@test.local'),
        (v_u2, 'b2@test.local'),
        (v_u3, 'b3@test.local'),
        (v_u4, 'b4@test.local'),
        (v_u5, 'b5@test.local'),
        (v_u6, 'b6@test.local')
    ON CONFLICT (id) DO NOTHING;

    INSERT INTO public.profiles (id, email, display_name, is_private)
    VALUES
        (v_u1, 'b1@test.local', 'BlendUser One', FALSE),
        (v_u2, 'b2@test.local', 'BlendUser Two', FALSE),
        (v_u3, 'b3@test.local', 'BlendUser Three', FALSE),
        (v_u4, 'b4@test.local', 'BlendUser Four', FALSE),
        (v_u5, 'b5@test.local', 'BlendUser Five', FALSE),
        (v_u6, 'b6@test.local', 'BlendUser Six', FALSE)
    ON CONFLICT (id) DO UPDATE SET display_name = EXCLUDED.display_name, is_private = FALSE;

    -- Pre-seed extra cap-test users before switching to role=authenticated
    FOR i IN 1..9 LOOP
        v_extra := ('00000000-0000-0000-0000-0000000000c' || i::TEXT)::UUID;
        INSERT INTO auth.users (id, email) VALUES (v_extra, 'cap' || i::TEXT || '@test.local') ON CONFLICT (id) DO NOTHING;
        INSERT INTO public.profiles (id, email, display_name) VALUES (v_extra, 'cap' || i::TEXT || '@test.local', 'CapUser ' || i::TEXT) ON CONFLICT (id) DO NOTHING;
    END LOOP;
    v_extra := '00000000-0000-0000-0000-0000000000ca'::UUID;
    INSERT INTO auth.users (id, email) VALUES (v_extra, 'cap11@test.local') ON CONFLICT (id) DO NOTHING;
    INSERT INTO public.profiles (id, email, display_name) VALUES (v_extra, 'cap11@test.local', 'CapUser 11') ON CONFLICT (id) DO NOTHING;

    PERFORM set_config('role', 'authenticated', TRUE);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);

    -- 1. Pre-creation candidate search works when p_playlist_id IS NULL
    v_res := public.search_blend_invite_candidates(NULL, 'BlendUser', 20);
    ASSERT v_res->>'status' = 'OK', 'pre-creation search failed';
    ASSERT jsonb_array_length(v_res->'candidates') >= 5, 'expected >= 5 candidates';

    -- 2. Lazy Blend creation via targeted invite (Alice -> Bob)
    v_res := public.create_targeted_blend_invite(NULL, v_u2, 7);
    ASSERT v_res->>'status' = 'OK', 'create_targeted_blend_invite failed';
    v_pl1 := (v_res->>'playlist_id')::UUID;
    v_inv1 := (v_res->>'invite_id')::UUID;

    -- Duplicate targeted invite returns ALREADY_INVITED idempotently
    v_res := public.create_targeted_blend_invite(v_pl1, v_u2, 7);
    ASSERT v_res->>'status' = 'ALREADY_INVITED', 'expected ALREADY_INVITED';

    -- 3. Plane G targeted RPCs reject Blend playlists with USE_BLEND_INVITE_RPC
    v_res := public.create_targeted_playlist_invite(v_pl1, v_u3, 'viewer', 7);
    ASSERT v_res->>'status' = 'USE_BLEND_INVITE_RPC', 'expected Plane G create guard';

    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u2::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.accept_targeted_playlist_invite(v_inv1);
    ASSERT v_res->>'status' = 'USE_BLEND_INVITE_RPC', 'expected Plane G accept guard';

    -- 4. Rolling-upgrade inbox: 0-arg hides Blends; (true) includes playlist_kind = 'blend'
    v_res := public.get_my_playlist_invites();
    ASSERT v_res->>'status' = 'OK', '0-arg get_my_playlist_invites failed';
    ASSERT NOT EXISTS (
        SELECT 1 FROM jsonb_array_elements(v_res->'invites') el
        WHERE el->>'invite_id' = v_inv1::TEXT
    ), '0-arg inbox must hide Blend invites';

    v_res := public.get_my_playlist_invites(TRUE);
    ASSERT v_res->>'status' = 'OK', '1-arg get_my_playlist_invites(true) failed';
    ASSERT EXISTS (
        SELECT 1 FROM jsonb_array_elements(v_res->'invites') el
        WHERE el->>'invite_id' = v_inv1::TEXT
          AND el->>'playlist_kind' = 'blend'
    ), 'inbox(true) must include Blend invite with playlist_kind=blend';

    -- 5. Accept targeted Blend invite as Bob -> activates {Alice, Bob} at epoch 1 + member_joined oplog
    v_res := public.accept_targeted_blend_invite(v_inv1);
    ASSERT v_res->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', 'accept_targeted_blend_invite failed';
    ASSERT (v_res->>'blend_epoch')::BIGINT = 1, 'expected epoch 1';
    ASSERT EXISTS (
        SELECT 1 FROM public.playlist_oplog
        WHERE playlist_id = v_pl1 AND op_kind = 'member_joined' AND actor_id = v_u2
    ), 'expected member_joined oplog row';

    -- 6. member_set_hash dedup across link + targeted channels
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_link := public.create_blend_invite(NULL, 7, 4, NULL);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u2::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.accept_blend_invite(v_link->>'raw_token');
    ASSERT v_res->>'status' = 'REDIRECTED_EXISTING', 'expected REDIRECTED_EXISTING';
    ASSERT (v_res->>'playlist_id')::UUID = v_pl1, 'expected redirect to v_pl1';

    -- 7. 5-member cap enforced across mixed targeted + link accepts
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.create_targeted_blend_invite(v_pl1, v_u3, 7);
    v_inv2 := (v_res->>'invite_id')::UUID;
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u3::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    ASSERT (public.accept_targeted_blend_invite(v_inv2))->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', 'u3 join failed';

    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.create_targeted_blend_invite(v_pl1, v_u4, 7);
    v_inv2 := (v_res->>'invite_id')::UUID;
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u4::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    ASSERT (public.accept_targeted_blend_invite(v_inv2))->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', 'u4 join failed';

    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_link := public.create_blend_invite(v_pl1, 7, 4, NULL);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u5::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    ASSERT (public.accept_blend_invite(v_link->>'raw_token'))->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', 'u5 join failed';

    -- 6th member is rejected
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u6::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.accept_blend_invite(v_link->>'raw_token');
    ASSERT v_res->>'status' = 'BLEND_CAP_REACHED', 'expected BLEND_CAP_REACHED for 6th member';

    -- 8. Pending targeted invite cap enforced at 10 per Blend
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.create_targeted_blend_invite(NULL, v_u3, 7);
    v_pl2 := (v_res->>'playlist_id')::UUID;
    FOR i IN 1..9 LOOP
        v_extra := ('00000000-0000-0000-0000-0000000000c' || i::TEXT)::UUID;
        v_res := public.create_targeted_blend_invite(v_pl2, v_extra, 7);
        ASSERT v_res->>'status' = 'OK', 'expected OK up to 10 pending invites';
    END LOOP;

    v_extra := '00000000-0000-0000-0000-0000000000ca'::UUID;
    v_res := public.create_targeted_blend_invite(v_pl2, v_extra, 7);
    ASSERT v_res->>'status' = 'PENDING_INVITE_CAP_REACHED', 'expected PENDING_INVITE_CAP_REACHED on 11th pending invite';
END $$;

ROLLBACK;
