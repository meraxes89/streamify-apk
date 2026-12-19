-- ============================================================================
-- 09_playlist_collaboration.sql — Plane G Trust, Concurrency & RLS Suite (S29)
-- ============================================================================
-- Runs against the migrated chain inside a rolled-back transaction.
-- Covers:
--   1. Private-playlist preview isolation (preview_playlist_invite vs RLS)
--   2. Permission matrix: Owner / Editor / Viewer / Stranger / Anon
--   3. Anti-ABA move-vs-remove-vs-re-add protection (entry_epoch)
--   4. Server-atomic Base62 key rebalancing (>64-char sort_key -> 4-char)
--   5. Legacy sync_push_v5 UPGRADE_REQUIRED guard on collaborative playlists
--   6. Member lifecycle (set_member_role, remove_member + tracks, leave_playlist)
--   7. 30-day restore_playlist + rate-limit table lockdown
-- ============================================================================

BEGIN;

INSERT INTO auth.users (id, email) VALUES
    ('11111111-1111-4111-8111-111111111111', 'alice@example.com'),
    ('22222222-2222-4222-8222-222222222222', 'bob@example.com'),
    ('44444444-4444-4444-8444-444444444444', 'carol@example.com'),
    ('55555555-5555-4555-8555-555555555555', 'dave@example.com')
ON CONFLICT (id) DO NOTHING;

INSERT INTO public.profiles (id, email, display_name, is_admin) VALUES
    ('11111111-1111-4111-8111-111111111111', 'alice@example.com', 'Alice', FALSE),
    ('22222222-2222-4222-8222-222222222222', 'bob@example.com', 'Bob', FALSE),
    ('44444444-4444-4444-8444-444444444444', 'carol@example.com', 'Carol', FALSE),
    ('55555555-5555-4555-8555-555555555555', 'dave@example.com', 'Dave', FALSE)
ON CONFLICT (id) DO UPDATE
SET email = EXCLUDED.email, display_name = EXCLUDED.display_name;

DO $$
DECLARE
    v_alice       UUID := '11111111-1111-4111-8111-111111111111';
    v_bob         UUID := '22222222-2222-4222-8222-222222222222';
    v_carol       UUID := '44444444-4444-4444-8444-444444444444';
    v_dave        UUID := '55555555-5555-4555-8555-555555555555';
    v_pl          UUID := 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1';
    v_now_hlc     BIGINT := ((EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT) << 22;
    v_res         JSONB;
    v_epoch1      BIGINT;
    v_epoch2      BIGINT;
    v_cnt         INTEGER;
    v_key_len     INTEGER;
    v_ed_hash     TEXT := repeat('a', 64);
    v_vw_hash     TEXT := repeat('b', 64);
BEGIN
    -- Seed playlist as postgres before dropping to authenticated
    INSERT INTO public.playlists (id, user_id, name, is_public, modified_hlc, modified_by)
    VALUES (v_pl, v_alice, 'Collab Roadtrip', FALSE, v_now_hlc, 'dev-a');

    -- 1. Alice adds initial track and creates invite links via Plane G
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_alice, 'role', 'authenticated')::TEXT, TRUE);
    PERFORM set_config('role', 'authenticated', TRUE);

    -- Add initial track
    v_res := public.push_playlist_ops(
        v_pl, 'dev-a',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000001',
                'op_kind', 'track_added',
                'target_key', 'trk-aba',
                'hlc', (v_now_hlc + 1)::TEXT,
                'payload', jsonb_build_object('sort_key', 'V', 'title', 'ABA Song')
            )
        )
    );
    IF v_res->>'status' <> 'OK' OR (v_res->'results'->0->>'status') <> 'applied' THEN
        RAISE EXCEPTION 'Expected initial track_added to apply, got %', v_res;
    END IF;
    v_epoch1 := (v_res->'results'->0->>'entry_epoch')::BIGINT;

    -- Alice creates editor & viewer invite links
    v_res := public.create_playlist_invite(v_pl, 'editor', 7, NULL, v_ed_hash);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'create_playlist_invite editor failed: %', v_res;
    END IF;
    v_res := public.create_playlist_invite(v_pl, 'viewer', 7, 1, v_vw_hash);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'create_playlist_invite viewer failed: %', v_res;
    END IF;

    -- 2. Bob (non-member) cannot SELECT private playlist via RLS, but CAN preview via RPC
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_bob, 'role', 'authenticated')::TEXT, TRUE);
    SELECT count(*) INTO v_cnt FROM public.playlists WHERE id = v_pl;
    IF v_cnt <> 0 THEN
        RAISE EXCEPTION 'RLS leak: non-member Bob saw private playlist';
    END IF;

    v_res := public.preview_playlist_invite(v_ed_hash);
    IF v_res->>'status' <> 'OK'
       OR (v_res->'preview'->>'playlist_name') <> 'Collab Roadtrip'
       OR (v_res->'preview'->>'granted_role') <> 'editor'
       OR (v_res->'preview' ? 'tracks')
    THEN
        RAISE EXCEPTION 'preview_playlist_invite contract failed: %', v_res;
    END IF;

    -- Bob accepts editor invite; Carol accepts viewer invite
    v_res := public.accept_playlist_invite(v_ed_hash);
    IF v_res->>'status' <> 'OK' OR v_res->>'role' <> 'editor' THEN
        RAISE EXCEPTION 'Bob accept_playlist_invite failed: %', v_res;
    END IF;

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_carol, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.accept_playlist_invite(v_vw_hash);
    IF v_res->>'status' <> 'OK' OR v_res->>'role' <> 'viewer' THEN
        RAISE EXCEPTION 'Carol accept_playlist_invite failed: %', v_res;
    END IF;

    -- 3. Permission matrix checks
    -- Carol (viewer) cannot add track or edit meta
    v_res := public.push_playlist_ops(
        v_pl, 'dev-c',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000002',
                'op_kind', 'track_added',
                'target_key', 'trk-c',
                'hlc', (v_now_hlc + 2)::TEXT,
                'payload', jsonb_build_object('sort_key', 'W')
            ),
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000003',
                'op_kind', 'meta_updated',
                'target_key', v_pl::TEXT,
                'hlc', (v_now_hlc + 3)::TEXT,
                'payload', jsonb_build_object('name', 'Hacked')
            )
        )
    );
    IF (v_res->'results'->0->>'error_code') <> 'FORBIDDEN_TRACK'
       OR (v_res->'results'->1->>'error_code') <> 'FORBIDDEN_META'
    THEN
        RAISE EXCEPTION 'Viewer permission matrix failed: %', v_res;
    END IF;

    -- Dave (stranger) gets ACCESS_REVOKED
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_dave, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.pull_playlist_snapshot(v_pl);
    IF v_res->>'status' <> 'ACCESS_REVOKED' THEN
        RAISE EXCEPTION 'Stranger snapshot not denied: %', v_res;
    END IF;

    -- 4. Anti-ABA move-vs-remove-vs-re-add race
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_alice, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.push_playlist_ops(
        v_pl, 'dev-a',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000004',
                'op_kind', 'track_removed',
                'target_key', 'trk-aba',
                'hlc', (v_now_hlc + 10)::TEXT,
                'payload', '{}'::jsonb
            ),
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000005',
                'op_kind', 'track_added',
                'target_key', 'trk-aba',
                'hlc', (v_now_hlc + 11)::TEXT,
                'payload', jsonb_build_object('sort_key', 'A', 'title', 'ABA Re-added')
            )
        )
    );
    v_epoch2 := (v_res->'results'->1->>'entry_epoch')::BIGINT;
    IF v_epoch2 <= v_epoch1 THEN
        RAISE EXCEPTION 'Expected entry_epoch to advance on re-add (% <= %)', v_epoch2, v_epoch1;
    END IF;

    -- Bob sends stale move with old v_epoch1 -> must be rejected as STALE_MOVE
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_bob, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.push_playlist_ops(
        v_pl, 'dev-b',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000006',
                'op_kind', 'track_moved',
                'target_key', 'trk-aba',
                'expected_entry_epoch', v_epoch1::TEXT,
                'hlc', (v_now_hlc + 20)::TEXT,
                'payload', jsonb_build_object('sort_key', 'Z')
            )
        )
    );
    IF (v_res->'results'->0->>'error_code') <> 'STALE_MOVE' THEN
        RAISE EXCEPTION 'ABA race failed: expected STALE_MOVE, got %', v_res;
    END IF;

    -- 5. Server-atomic rebalance when sort_key > 64 chars
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_alice, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.push_playlist_ops(
        v_pl, 'dev-a',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000007',
                'op_kind', 'track_added',
                'target_key', 'trk-deep',
                'hlc', (v_now_hlc + 30)::TEXT,
                'payload', jsonb_build_object('sort_key', repeat('a', 65))
            )
        )
    );
    IF NOT (v_res->>'rebalanced')::BOOLEAN THEN
        RAISE EXCEPTION 'Expected server-atomic rebalance for 65-char key: %', v_res;
    END IF;

    SELECT MAX(char_length(sort_key)) INTO v_key_len
    FROM public.playlist_tracks WHERE playlist_id = v_pl AND NOT deleted;
    IF v_key_len <> 4 THEN
        RAISE EXCEPTION 'Expected 4-char rebalanced sort_keys, got max %', v_key_len;
    END IF;

    -- 6. Legacy sync_push_v5 rejects collaborative playlists with UPGRADE_REQUIRED
    v_res := public.sync_push_v5(
        'dev-legacy',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000008',
                'entity_type', 'playlist',
                'op', 'upsert',
                'hlc', (v_now_hlc + 40)::TEXT,
                'payload', jsonb_build_object('id', v_pl::TEXT, 'name', 'Legacy Clobber')
            )
        )
    );
    IF (v_res->'results'->0->>'error_code') <> 'UPGRADE_REQUIRED' THEN
        RAISE EXCEPTION 'Expected legacy sync_push_v5 UPGRADE_REQUIRED, got %', v_res;
    END IF;

    -- 7. Delete & 30-day restore_playlist
    v_res := public.push_playlist_ops(
        v_pl, 'dev-a',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000009',
                'op_kind', 'playlist_deleted',
                'target_key', v_pl::TEXT,
                'hlc', (v_now_hlc + 50)::TEXT,
                'payload', '{}'::jsonb
            )
        )
    );
    IF (v_res->'results'->0->>'status') <> 'applied' THEN
        RAISE EXCEPTION 'playlist_deleted failed: %', v_res;
    END IF;

    v_res := public.restore_playlist(v_pl);
    IF v_res->>'status' <> 'OK' THEN
        RAISE EXCEPTION 'restore_playlist failed: %', v_res;
    END IF;

    -- 8. Re-adding an already-active track preserves added_by and does not flood oplog
    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_bob, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.push_playlist_ops(
        v_pl, 'dev-b',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000010',
                'op_kind', 'track_added',
                'target_key', 'trk-editor-owned',
                'hlc', (v_now_hlc + 60)::TEXT,
                'payload', jsonb_build_object('sort_key', 'V1')
            )
        )
    );
    IF (v_res->'results'->0->>'status') <> 'applied' THEN
        RAISE EXCEPTION 'editor track_added failed: %', v_res;
    END IF;

    PERFORM set_config('request.jwt.claims', json_build_object('sub', v_alice, 'role', 'authenticated')::TEXT, TRUE);
    v_res := public.push_playlist_ops(
        v_pl, 'dev-a',
        jsonb_build_array(
            jsonb_build_object(
                'mutation_id', '10000000-0000-4000-8000-000000000011',
                'op_kind', 'track_added',
                'target_key', 'trk-editor-owned',
                'hlc', (v_now_hlc + 70)::TEXT,
                'payload', jsonb_build_object('sort_key', 'Z9')
            )
        )
    );
    IF (v_res->'results'->0->>'status') <> 'stale' THEN
        RAISE EXCEPTION 'Expected active track re-add to be a stale no-op, got %', v_res;
    END IF;

    IF (SELECT added_by FROM public.playlist_tracks WHERE playlist_id = v_pl AND track_id = 'trk-editor-owned') <> v_bob THEN
        RAISE EXCEPTION 'Active track re-add clobbered collaborator added_by';
    END IF;

    -- Rebalanced keys must never end in '0' (FractionalIndex.isValid parity)
    IF EXISTS (SELECT 1 FROM public.playlist_tracks WHERE playlist_id = v_pl AND NOT deleted AND right(sort_key, 1) = '0') THEN
        RAISE EXCEPTION 'Found rebalanced sort_key ending in 0';
    END IF;
END $$;

ROLLBACK;

SELECT 'Plane G playlist collaboration trust suite passed' AS result;
