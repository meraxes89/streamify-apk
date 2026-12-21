-- ============================================================================
-- Plane H (Streamify Blend) SQL Regression Suite
-- ============================================================================
BEGIN;

SELECT set_config('request.jwt.claims', jsonb_build_object('sub', '00000000-0000-0000-0000-0000000000a1', 'role', 'authenticated')::TEXT, TRUE);

DO $$
DECLARE
    v_u1 UUID := '00000000-0000-0000-0000-0000000000a1';
    v_u2 UUID := '00000000-0000-0000-0000-0000000000a2';
    v_u3 UUID := '00000000-0000-0000-0000-0000000000a3';
    v_inv1 JSONB;
    v_inv2 JSONB;
    v_acc1 JSONB;
    v_acc_dup JSONB;
    v_pl1 UUID;
    v_commit JSONB;
    v_stale JSONB;
    v_delta JSONB;
    v_push JSONB;
    v_leave JSONB;
BEGIN
    INSERT INTO public.profiles (id, display_name)
    VALUES (v_u1, 'Alice'), (v_u2, 'Bob'), (v_u3, 'Charlie')
    ON CONFLICT (id) DO NOTHING;

    -- 1. Create unmaterialized Blend invite as Alice (zero playlists/blend_sessions rows)
    PERFORM set_config('search_path', 'public, private, pg_temp', TRUE);
    v_inv1 := public.create_blend_invite(NULL, 7, 4, NULL, NULL, NULL);
    ASSERT v_inv1->>'status' = 'OK', 'create_blend_invite failed';
    ASSERT (v_inv1->>'raw_token') ~ '^[0-9a-f]{48}$', 'expected 48-char lowercase hex raw_token';
    ASSERT v_inv1->>'playlist_id' IS NULL, 'expected NULL playlist_id before first accept';

    -- 2. Accept as Bob -> materializes & activates {Alice, Bob} at epoch 1
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u2::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_acc1 := public.accept_blend_invite(v_inv1->>'raw_token');
    ASSERT v_acc1->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', 'accept_blend_invite failed';
    ASSERT (v_acc1->>'blend_epoch')::BIGINT = 1, 'expected epoch 1';
    v_pl1 := (v_acc1->>'playlist_id')::UUID;
    ASSERT (SELECT modified_by FROM public.playlists WHERE id = v_pl1) = 'plane_h', 'expected modified_by=plane_h on materialized Blend';

    -- 3. Generic link accepted by Bob when {Alice, Bob} already share a 1:1 Blend
    --    returns ALREADY_EXISTS without hijacking v_pl1
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_inv2 := public.create_blend_invite(NULL, 7, 4, NULL, NULL, NULL);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u2::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_acc_dup := public.accept_blend_invite(v_inv2->>'raw_token');
    ASSERT v_acc_dup->>'status' = 'ALREADY_EXISTS', 'expected ALREADY_EXISTS without hijacking 1:1 Blend';
    ASSERT (v_acc_dup->>'playlist_id')::UUID = v_pl1, 'expected existing playlist_id v_pl1';

    -- 4. Commit slate with CAS epoch = 1 -> 2, and reject stale epoch = 1
    v_commit := public.commit_blend_slate(
        v_pl1,
        1,
        jsonb_build_array(
            jsonb_build_object('video_id', 'dQw4w9WgXcQ', 'title', 'Never Gonna', 'artist_name', 'Rick', 'duration_sec', 213, 'primary_contributor', v_u1::TEXT),
            jsonb_build_object('video_id', '9bZkp7q19f0', 'title', 'Gangnam', 'artist_name', 'PSY', 'duration_sec', 252, 'primary_contributor', v_u2::TEXT)
        ),
        '{"v":1,"match_pct":84}'::jsonb,
        84
    );
    ASSERT v_commit->>'status' = 'OK', 'commit_blend_slate failed';
    ASSERT (v_commit->>'blend_epoch')::BIGINT = 2, 'expected epoch 2';
    ASSERT (SELECT mutation_id FROM public.playlist_oplog WHERE playlist_id = v_pl1 LIMIT 1) IS NOT NULL, 'expected non-null oplog mutation_id';

    v_stale := public.commit_blend_slate(
        v_pl1,
        1,
        jsonb_build_array(jsonb_build_object('video_id', 'dQw4w9WgXcQ', 'title', 'X', 'duration_sec', 100)),
        '{"v":1}'::jsonb,
        50
    );
    ASSERT v_stale->>'status' = 'EPOCH_CONFLICT', 'expected EPOCH_CONFLICT on stale epoch';

    -- 5. Verify SEQ_EXPIRED and BLEND_READ_ONLY on Plane G
    v_delta := public.pull_playlist_delta(v_pl1, 0, 100);
    ASSERT v_delta->>'status' = 'SEQ_EXPIRED', 'expected SEQ_EXPIRED for Blend';

    v_push := public.push_playlist_ops(v_pl1, 'dev1', '[]'::jsonb);
    ASSERT v_push->>'status' = 'BLEND_READ_ONLY', 'expected BLEND_READ_ONLY on push_playlist_ops';

    -- 6. Invite Charlie (3-member expansion) then Alice (owner) leaves -> transfers ownership to Bob
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_inv2 := public.create_blend_invite(v_pl1, 7, 4, NULL);
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u3::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_acc1 := public.accept_blend_invite(v_inv2->>'raw_token');
    ASSERT v_acc1->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', 'Charlie join failed';

    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_leave := public.leave_blend(v_pl1);
    ASSERT v_leave->>'status' = 'LEFT_NEEDS_ASSEMBLY', 'Owner leave_blend failed';
    ASSERT (SELECT user_id FROM public.playlists WHERE id = v_pl1) = v_u2, 'Ownership should transfer to Bob';
END $$;

ROLLBACK;
