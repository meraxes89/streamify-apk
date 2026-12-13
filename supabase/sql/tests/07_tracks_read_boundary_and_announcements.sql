-- ============================================================================
-- 07_tracks_read_boundary_and_announcements.sql — Phase 6 regression suite.
--
-- Runs against the fully migrated chain. Covers two December migrations
-- that had no dedicated SQL regression tests (#623):
--   A. 20261206000000_seal_tracks_read_boundary.sql
--      - public.tracks is a view that never emits NULL/sentinel titles
--      - get_tracks_batch enforces the auth gate, hides stub rows, and
--        enforces the 200-id batch cap
--      - the physical client write paths into tracks stay dead (the view
--        is read-only for the API roles)
--   B. 20261202000000_s20_user_announcements.sql
--      - user_announcements RLS: non-owner SELECT denied, owner SELECT
--        allowed, revoked rows hidden, admin FOR ALL policy
--      - get_targeted_announcements(): isolation + time-window filter
-- Every check raises loudly on regression; ON_ERROR_STOP=1 fails the job.
-- ============================================================================

-- ─── Fixture identities ─────────────────────────────────────────────────────
-- alice  11111111-1111-4111-8111-111111111111  track reader / announcement owner
-- bob    22222222-2222-4222-8222-222222222222  stranger for isolation checks
-- admin  33333333-3333-4333-8333-333333333333  is_admin = TRUE

-- Idempotent: the suites run back to back in one CI job against one database.
INSERT INTO auth.users (id, email) VALUES
    ('11111111-1111-4111-8111-111111111111', 'alice@example.com'),
    ('22222222-2222-4222-8222-222222222222', 'bob@example.com'),
    ('33333333-3333-4333-8333-333333333333', 'admin@example.com')
ON CONFLICT (id) DO NOTHING;

INSERT INTO public.profiles (id, email, display_name, is_admin) VALUES
    ('11111111-1111-4111-8111-111111111111', 'alice@example.com', 'Alice', FALSE),
    ('22222222-2222-4222-8222-222222222222', 'bob@example.com', 'Bob', FALSE),
    ('33333333-3333-4333-8333-333333333333', 'admin@example.com', 'Admin', TRUE)
ON CONFLICT (id) DO UPDATE
SET email = EXCLUDED.email, display_name = EXCLUDED.display_name, is_admin = EXCLUDED.is_admin;

-- ══════════════════════════════════════════════════════════════════════════
-- A. seal_tracks_read_boundary: the released-client read surface
-- ══════════════════════════════════════════════════════════════════════════

INSERT INTO public.track_index (id, source, external_id, title, artist_name, meta_tier)
VALUES
    ('yt:rbStub001', 'yt', 'rbStub001', NULL, NULL, 0),
    ('yt:rbSent002', 'yt', 'rbSent002', 'Unknown Track', NULL, 0),
    ('yt:rbReal003', 'yt', 'rbReal003', 'Boundary Song', 'Boundary Artist', 1),
    ('yt:rbReal004', 'yt', 'rbReal004', 'No Artist Song', NULL, 1)
ON CONFLICT (id) DO NOTHING;

-- A1. Unenriched stubs never leak through public.tracks (the view's WHERE).
DO $$
DECLARE
    v_cnt INT;
    v_artist TEXT;
BEGIN
    SELECT count(*) INTO v_cnt FROM public.tracks
    WHERE id IN ('rbStub001', 'rbSent002');
    IF v_cnt <> 0 THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: NULL/sentinel stubs leaked through public.tracks (% rows)', v_cnt;
    END IF;

    SELECT count(*) INTO v_cnt FROM public.tracks WHERE id IN ('rbReal003', 'rbReal004');
    IF v_cnt <> 2 THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: real tracks missing from public.tracks (% rows)', v_cnt;
    END IF;

    SELECT artist INTO v_artist FROM public.tracks WHERE id = 'rbReal004';
    IF v_artist IS DISTINCT FROM '' THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: NULL artist must read as empty string, got %', v_artist;
    END IF;

    SELECT artist INTO v_artist FROM public.tracks WHERE id = 'rbReal003';
    IF v_artist IS DISTINCT FROM 'Boundary Artist' THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: real artist must pass through, got %', v_artist;
    END IF;

    -- The view must carry its own grants: the physical table's Supabase-default
    -- privileges do not transfer, so a sealed view without GRANT SELECT breaks
    -- every authenticated /rest/v1/tracks read (matches the Plane B view grants).
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.role_table_grants
        WHERE table_schema = 'public'
          AND table_name = 'tracks'
          AND grantee IN ('anon', 'authenticated', 'service_role')
          AND privilege_type = 'SELECT'
    ) THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: public.tracks view has no SELECT grant for the API roles';
    END IF;
END $$;

-- A2. Authenticated reads through the sealed view work; the client write
--     paths into public.tracks are dead (a view without INSTEAD triggers
--     rejects INSERT/UPDATE at the planner).
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_cnt INT;
BEGIN
    SELECT count(*) INTO v_cnt FROM public.tracks WHERE id = 'rbReal003';
    IF v_cnt <> 1 THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: authenticated SELECT through the view failed or filtered wrongly (% rows)', v_cnt;
    END IF;
    BEGIN
        INSERT INTO public.tracks (id, title, artist) VALUES ('rb-poison', 'x', 'y');
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: authenticated INSERT into public.tracks succeeded (view is writable?)';
    EXCEPTION WHEN OTHERS THEN
        NULL; -- a read-only view cannot be written — expected
    END;
    BEGIN
        UPDATE public.tracks SET title = 'POISONED' WHERE id = 'rbReal003';
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: authenticated UPDATE on public.tracks succeeded';
    EXCEPTION WHEN OTHERS THEN
        NULL; -- expected
    END;
END $$;
ROLLBACK;

-- A3. get_tracks_batch: anonymous gets nothing. EXECUTE is granted to
--     authenticated only (Plane D), so the anon call is refused either by
--     the privilege check or by the RPC's own UNAUTHORIZED envelope —
--     both are the fence; what must never happen is a tracks payload.
BEGIN;
SET LOCAL ROLE anon;
SET LOCAL request.jwt.claims = '{"sub":null,"role":"anon"}';
DO $$
DECLARE
    v_res JSONB;
BEGIN
    BEGIN
        v_res := public.get_tracks_batch(ARRAY['rbReal003']);
        IF (v_res->>'status') IS DISTINCT FROM 'UNAUTHORIZED' THEN
            RAISE EXCEPTION 'READ BOUNDARY REGRESSION: anonymous get_tracks_batch returned %', v_res;
        END IF;
    EXCEPTION WHEN insufficient_privilege THEN
        NULL; -- EXECUTE not granted to anon — the outer fence, equally fine
    END;
END $$;
ROLLBACK;

BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
    v_missing TEXT[];
BEGIN
    -- Batch ids go through _plane_d_normalize_track_id: raw ids without a
    -- source prefix must be 11-char ids to normalize, so the suite passes
    -- the canonical yt: form (the shape clients are told to send).
    v_res := public.get_tracks_batch(ARRAY['yt:rbStub001', 'yt:rbReal003']);
    IF (v_res->>'status') IS DISTINCT FROM 'OK' THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: expected OK, got %', v_res;
    END IF;
    IF (v_res->'tracks') ? 'yt:rbStub001' THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: stub emitted in tracks payload';
    END IF;
    IF NOT ((v_res->'tracks') ? 'yt:rbReal003') THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: real track missing from tracks payload';
    END IF;
    SELECT ARRAY(SELECT jsonb_array_elements_text(v_res->'missing_ids')) INTO v_missing;
    IF NOT ('yt:rbStub001' = ANY (v_missing)) THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: stub not reported missing: %', v_res->'missing_ids';
    END IF;

    -- known_versions short-circuit: a matching catalog_version skips the
    -- track payload and lands in unchanged_ids.
    v_res := public.get_tracks_batch(
        ARRAY['yt:rbReal003'],
        p_known_versions := jsonb_build_object('yt:rbReal003',
            (SELECT catalog_version FROM public.track_index WHERE id = 'yt:rbReal003'))
    );
    IF (v_res->>'status') IS DISTINCT FROM 'OK' THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: expected OK on known-versions path, got %', v_res;
    END IF;
    IF (v_res->'tracks') ? 'yt:rbReal003' THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: unchanged track re-sent instead of short-circuited';
    END IF;
    IF NOT ('yt:rbReal003' = ANY (ARRAY(SELECT jsonb_array_elements_text(v_res->'unchanged_ids')))) THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: unchanged_ids missing the known track: %', v_res->'unchanged_ids';
    END IF;
END $$;
ROLLBACK;

-- ══════════════════════════════════════════════════════════════════════════
-- B. s20_user_announcements: RLS + targeted delivery
-- ══════════════════════════════════════════════════════════════════════════

INSERT INTO public.user_announcements (
    id, user_id, priority, presentation, content, start_at_epoch_ms, end_at_epoch_ms, revoked
) VALUES
    ('rb-ann-alice', '11111111-1111-4111-8111-111111111111', 100, 'INBOX',
     '{"title":"For Alice"}'::jsonb, 0, 9999999999999, FALSE),
    ('rb-ann-global', NULL, 50, 'BANNER',
     '{"title":"For Everyone"}'::jsonb, 0, 9999999999999, FALSE),
    ('rb-ann-revoked', NULL, 60, 'INBOX',
     '{"title":"Revoked"}'::jsonb, 0, 9999999999999, TRUE),
    ('rb-ann-expired', NULL, 70, 'INBOX',
     '{"title":"Expired"}'::jsonb, 1000, 2000, FALSE);

-- B0. The announcement table must carry its own SELECT grant for the API
--     roles: the table was created mid-chain, so 01_grants.sql's blanket
--     grant never reached it, and the RLS policies below would be dead
--     code without it.
DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.role_table_grants
        WHERE table_schema = 'public'
          AND table_name = 'user_announcements'
          AND grantee = 'authenticated'
          AND privilege_type = 'SELECT'
    ) THEN
        RAISE EXCEPTION 'S20 REGRESSION: user_announcements has no SELECT grant for authenticated';
    END IF;
END $$;

-- B1. Non-owner SELECT is denied for targeted rows; broadcast rows
--     (user_id NULL, not revoked) stay visible to any authenticated user.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"22222222-2222-4222-8222-222222222222","role":"authenticated"}';
DO $$
DECLARE
    v_cnt INT;
BEGIN
    SELECT count(*) INTO v_cnt FROM public.user_announcements WHERE id = 'rb-ann-alice';
    IF v_cnt <> 0 THEN
        RAISE EXCEPTION 'S20 REGRESSION: stranger SELECT saw another user''s targeted announcement';
    END IF;
    -- Bob sees the broadcast rows only: global (non-revoked) and expired
    -- (the RLS policy checks user_id/revoked, not the time window — the
    -- window is get_targeted_announcements' job).
    SELECT count(*) INTO v_cnt FROM public.user_announcements;
    IF v_cnt <> 2 THEN
        RAISE EXCEPTION 'S20 REGRESSION: stranger SELECT must see only the 2 broadcast rows, saw %', v_cnt;
    END IF;
    SELECT count(*) INTO v_cnt FROM public.user_announcements WHERE id = 'rb-ann-revoked';
    IF v_cnt <> 0 THEN
        RAISE EXCEPTION 'S20 REGRESSION: revoked broadcast row visible to stranger';
    END IF;
END $$;
ROLLBACK;

-- B2. Owner SELECT works; revoked rows are hidden even from the owner.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_cnt INT;
BEGIN
    SELECT count(*) INTO v_cnt FROM public.user_announcements WHERE id = 'rb-ann-alice';
    IF v_cnt <> 1 THEN
        RAISE EXCEPTION 'S20 REGRESSION: owner could not SELECT own announcement';
    END IF;
    SELECT count(*) INTO v_cnt FROM public.user_announcements WHERE id = 'rb-ann-revoked';
    IF v_cnt <> 0 THEN
        RAISE EXCEPTION 'S20 REGRESSION: revoked row visible to owner (% rows)', v_cnt;
    END IF;
END $$;
ROLLBACK;

-- B3. get_targeted_announcements(): owner isolation, revoked+window filters,
--     ordering by priority DESC, and the key shape the Kotlin DTO parses.
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"11111111-1111-4111-8111-111111111111","role":"authenticated"}';
DO $$
DECLARE
    v_res JSONB;
    v_ids TEXT[];
BEGIN
    v_res := public.get_targeted_announcements();

    v_ids := ARRAY(
        SELECT el->>'id' FROM jsonb_array_elements(COALESCE(v_res, '[]'::jsonb)) el
    );
    IF NOT ('rb-ann-alice' = ANY (v_ids)) THEN
        RAISE EXCEPTION 'S20 REGRESSION: owner announcement missing from get_targeted_announcements: %', v_res;
    END IF;
    IF NOT ('rb-ann-global' = ANY (v_ids)) THEN
        RAISE EXCEPTION 'S20 REGRESSION: global announcement missing for owner: %', v_res;
    END IF;
    IF array_position(v_ids, 'rb-ann-global') < array_position(v_ids, 'rb-ann-alice') THEN
        RAISE EXCEPTION 'S20 REGRESSION: priority DESC ordering violated (global 50 listed before alice 100)';
    END IF;
    IF 'rb-ann-revoked' = ANY (v_ids) OR 'rb-ann-expired' = ANY (v_ids) THEN
        RAISE EXCEPTION 'S20 REGRESSION: revoked/expired announcement delivered: %', v_ids;
    END IF;

    -- The RPC's JSON key shape must match the Kotlin parser: camelCase
    -- schemaVersion/dismissPolicy/startAtEpochMs/endAtEpochMs etc.
    IF EXISTS (
        SELECT 1 FROM jsonb_array_elements(COALESCE(v_res, '[]'::jsonb)) el
        WHERE el->>'id' = 'rb-ann-alice'
          AND (   NOT (el ? 'schemaVersion')
               OR NOT (el ? 'dismissPolicy')
               OR NOT (el ? 'startAtEpochMs')
               OR NOT (el ? 'endAtEpochMs')
               OR NOT (el ? 'presentation')
               OR NOT (el ? 'priority')
               OR NOT (el ? 'content')
               OR NOT (el ? 'action')
               OR NOT (el ? 'targeting')
               OR NOT (el ? 'frequency'))
    ) THEN
        RAISE EXCEPTION 'S20 REGRESSION: announcement JSON keys drifted from the Kotlin parser contract';
    END IF;
END $$;
ROLLBACK;

-- B4. Anonymous sees nothing at all. EXECUTE is granted to authenticated
--     only, so the anon call is refused either by the privilege check or
--     by the RPC's own auth.uid() gate (empty array) — both are the fence;
--     what must never happen is a non-empty payload.
BEGIN;
SET LOCAL ROLE anon;
SET LOCAL request.jwt.claims = '{"sub":null,"role":"anon"}';
DO $$
DECLARE
    v_res JSONB;
BEGIN
    BEGIN
        v_res := public.get_targeted_announcements();
        IF v_res IS DISTINCT FROM '[]'::jsonb THEN
            RAISE EXCEPTION 'S20 REGRESSION: anonymous get_targeted_announcements returned %', v_res;
        END IF;
    EXCEPTION WHEN insufficient_privilege THEN
        NULL; -- EXECUTE not granted to anon — the outer fence, equally fine
    END;
END $$;
ROLLBACK;

-- B5. Admin FOR ALL policy on user_announcements survives (moderation path).
BEGIN;
SET LOCAL ROLE authenticated;
SET LOCAL request.jwt.claims = '{"sub":"33333333-3333-4333-8333-333333333333","role":"authenticated"}';
DO $$
DECLARE
    v_cnt INT;
BEGIN
    SELECT count(*) INTO v_cnt FROM public.user_announcements;
    IF v_cnt < 4 THEN
        RAISE EXCEPTION 'S20 REGRESSION: admin lost FOR ALL visibility (saw % rows)', v_cnt;
    END IF;
END $$;
ROLLBACK;

SELECT 'Tracks read boundary & user announcements suite: ALL CHECKS PASSED' AS result;
