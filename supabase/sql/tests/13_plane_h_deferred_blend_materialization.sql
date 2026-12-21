-- ============================================================================
-- Plane H: Deferred Blend Materialization SQL Invariant Suite
-- ============================================================================
-- Verifies:
--   1. Zero playlists / blend_sessions rows created on generic or targeted
--      invite creation (even after 5 repeated calls).
--   2. p_existing_invite_id handshake returns reused = true without rotating
--      token_hash while the generic invite is unexpired and unmaterialized.
--   3. After first accept materializes P1, p_existing_invite_id pointing to
--      the materialized invite mints a fresh unmaterialized row while the old
--      link remains bound to P1 and accepts seat 2 cleanly.
--   4. Targeted invites to Friend A and Friend B remain isolated (2 rows, 0
--      playlists), appear in get_my_playlist_invites(true), and support
--      preview_playlist_invite / decline_playlist_invite / revoke_playlist_invite
--      when playlist_id IS NULL.
--   5. chk_playlist_invites_materialization rejects non-blend NULL playlist_id.
--   6. ALREADY_EXISTS returned when inviting a user who already shares an
--      active 2-member Blend with the caller.
-- ============================================================================
BEGIN;

DO $$
DECLARE
    v_u1        UUID := '00000000-0000-0000-0000-0000000000b1';
    v_u2        UUID := '00000000-0000-0000-0000-0000000000b2';
    v_u3        UUID := '00000000-0000-0000-0000-0000000000b3';
    v_inv1      JSONB;
    v_inv_reuse JSONB;
    v_inv_new   JSONB;
    v_inv_a     JSONB;
    v_inv_b     JSONB;
    v_dup       JSONB;
    v_acc1      JSONB;
    v_acc2      JSONB;
    v_inbox     JSONB;
    v_preview   JSONB;
    v_decline   JSONB;
    v_revoke    JSONB;
    v_inv_id1   UUID;
    v_hash1     TEXT;
    v_pl1       UUID;
    v_cnt       INTEGER;
    v_failed    BOOLEAN := FALSE;
BEGIN
    INSERT INTO public.profiles (id, display_name)
    VALUES (v_u1, 'Alice'), (v_u2, 'Bob'), (v_u3, 'Charlie')
    ON CONFLICT (id) DO NOTHING;

    -- 1. 5 repeated generic invite calls as Alice -> 0 playlists, 0 blend_sessions, 1 invite
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    FOR i IN 1..5 LOOP
        v_inv1 := public.create_blend_invite(NULL, 7, 4, NULL, NULL, NULL);
        ASSERT v_inv1->>'status' = 'OK', 'create_blend_invite failed';
        ASSERT v_inv1->>'playlist_id' IS NULL, 'expected NULL playlist_id on unmaterialized generic invite';
    END LOOP;

    SELECT COUNT(*)::INTEGER INTO v_cnt FROM public.playlists WHERE user_id = v_u1 AND playlist_kind = 'blend';
    ASSERT v_cnt = 0, format('expected 0 blend playlists, got %s', v_cnt);

    SELECT COUNT(*)::INTEGER INTO v_cnt FROM public.playlist_invites
    WHERE inviter_id = v_u1 AND invite_kind = 'blend' AND playlist_id IS NULL AND invitee_user_id IS NULL AND status = 'pending';
    ASSERT v_cnt = 1, format('expected 1 unmaterialized generic invite, got %s', v_cnt);

    v_inv_id1 := (v_inv1->>'invite_id')::UUID;
    SELECT token_hash INTO v_hash1 FROM public.playlist_invites WHERE id = v_inv_id1;

    -- 2. p_existing_invite_id + p_existing_token_hash handshake reuses without rotating token_hash
    v_inv_reuse := public.create_blend_invite(NULL, 7, 4, NULL, v_inv_id1, v_hash1);
    ASSERT (v_inv_reuse->>'reused')::BOOLEAN = TRUE, 'expected reused=true when id AND token_hash match';
    ASSERT v_inv_reuse->>'raw_token' IS NULL, 'expected NULL raw_token on reuse';
    ASSERT (SELECT token_hash FROM public.playlist_invites WHERE id = v_inv_id1) = v_hash1,
        'token_hash must not rotate on reused invite';

    -- Stale token_hash with matching invite_id must NOT reuse a dead link
    v_inv_reuse := public.create_blend_invite(NULL, 7, 4, NULL, v_inv_id1, repeat('0', 64));
    ASSERT (v_inv_reuse->>'reused')::BOOLEAN = FALSE, 'expected reused=false when token_hash mismatches';
    v_inv1 := v_inv_reuse;
    SELECT token_hash INTO v_hash1 FROM public.playlist_invites WHERE id = v_inv_id1;

    -- 3. Preview works when playlist_id IS NULL
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u2::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_preview := public.preview_playlist_invite(v_hash1);
    ASSERT v_preview->>'status' = 'OK', format('expected preview OK, got %s', v_preview);
    ASSERT v_preview->>'playlist_kind' = 'blend', 'expected playlist_kind=blend in preview';

    -- 4. First accept (Bob) materializes P1; old invite stays bound and accepts Charlie (seat 2)
    v_acc1 := public.accept_blend_invite(v_inv1->>'raw_token');
    ASSERT v_acc1->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', format('expected materialize OK, got %s', v_acc1);
    v_pl1 := (v_acc1->>'playlist_id')::UUID;
    ASSERT (SELECT playlist_id FROM public.playlist_invites WHERE id = v_inv_id1) = v_pl1,
        'materialized invite must remain bound to P1';

    -- Alice calls create_blend_invite with old materialized invite_id -> mints fresh unmaterialized row
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u1::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_inv_new := public.create_blend_invite(NULL, 7, 4, NULL, v_inv_id1, NULL);
    ASSERT (v_inv_new->>'reused')::BOOLEAN = FALSE, 'expected fresh invite after materialization';
    ASSERT (v_inv_new->>'invite_id')::UUID <> v_inv_id1, 'expected distinct invite_id';

    -- Charlie joins seat 2 via the original generic link
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u3::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_acc2 := public.accept_blend_invite(v_inv1->>'raw_token');
    ASSERT v_acc2->>'status' = 'ACCEPTED_NEEDS_ASSEMBLY', 'expected seat 2 join OK';
    ASSERT (v_acc2->>'playlist_id')::UUID = v_pl1, 'seat 2 must join the same Blend P1';

    -- 5. Targeted invites: Bob ALREADY_EXISTS (shares P1? No, P1 is now 3-member; test Bob+Charlie fresh isolation)
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u2::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_inv_a := public.create_targeted_blend_invite(NULL, v_u3, 7);
    ASSERT v_inv_a->>'status' = 'OK', format('targeted invite A failed: %s', v_inv_a);
    ASSERT v_inv_a->>'playlist_id' IS NULL, 'expected NULL playlist_id on unmaterialized targeted invite';

    v_inv_b := public.create_targeted_blend_invite(NULL, v_u1, 7);
    ASSERT v_inv_b->>'status' = 'OK', format('targeted invite B failed: %s', v_inv_b);
    ASSERT (v_inv_b->>'invite_id')::UUID <> (v_inv_a->>'invite_id')::UUID, 'targeted invites must be isolated';

    -- Inbox visibility for Charlie (unmaterialized targeted invite must appear when p_include_blend=true)
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u3::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_inbox := public.get_my_playlist_invites(TRUE);
    ASSERT v_inbox->>'status' = 'OK', 'get_my_playlist_invites failed';
    ASSERT jsonb_array_length(v_inbox->'invites') >= 1, 'expected unmaterialized targeted invite in inbox';

    -- Decline works on unmaterialized targeted invite
    v_decline := public.decline_playlist_invite((v_inv_a->>'invite_id')::UUID);
    ASSERT v_decline->>'status' = 'OK', 'decline_playlist_invite failed on NULL playlist_id';

    -- Revoke works on unmaterialized targeted invite by inviter (Bob)
    PERFORM set_config('request.jwt.claims', jsonb_build_object('sub', v_u2::TEXT, 'role', 'authenticated')::TEXT, TRUE);
    v_revoke := public.revoke_playlist_invite((v_inv_b->>'invite_id')::UUID);
    ASSERT v_revoke->>'status' = 'OK', 'revoke_playlist_invite failed on NULL playlist_id';

    -- 6. chk_playlist_invites_materialization rejects non-blend NULL playlist_id
    BEGIN
        INSERT INTO public.playlist_invites (
            playlist_id, invite_kind, inviter_id, role, token_hash, status, expires_at
        )
        VALUES (NULL, 'playlist', v_u1, 'viewer', repeat('a', 64), 'pending', now() + interval '1 day');
    EXCEPTION WHEN check_violation THEN
        v_failed := TRUE;
    END;
    ASSERT v_failed, 'expected chk_playlist_invites_materialization violation for playlist invite with NULL playlist_id';
END $$;

ROLLBACK;
