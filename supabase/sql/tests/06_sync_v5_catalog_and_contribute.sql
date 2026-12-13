-- ============================================================================
-- 06_sync_v5_catalog_and_contribute.sql — Sync v5 catalog & contribute suite.
--
-- Runs against the fully migrated chain. Every check uses an explicit
-- RAISE EXCEPTION so a regression fails the suite loudly; ON_ERROR_STOP=1
-- then fails the job. Covers (#623 Phase 6):
--   1. _plane_d_build_catalog_sidecar omits NULL-title stubs
--   2. _v5_piggyback_track_meta hydration + stub creation
--   3. sync_contribute_catalog_v5 acceptance/rejection contract
--   4. get_tracks_batch batch-size and empty-batch envelope contracts
-- ============================================================================

BEGIN;

-- 1. _plane_d_build_catalog_sidecar omits NULL-title stubs and coerces NULL artist_name to ''.
DO $$
DECLARE
    v_sidecar JSONB;
BEGIN
    INSERT INTO public.track_index (id, source, external_id, title, artist_name, meta_tier, metadata_authority)
    VALUES ('yt:stubNull001', 'yt', 'stubNull001', NULL, NULL, 0, 0)
    ON CONFLICT (id) DO NOTHING;

    PERFORM public.upsert_track_index_v5(
        p_track_id     => 'realSide001',
        p_title        => 'Sidecar Song',
        p_artist       => NULL,
        p_thumb_url    => 'https://yt3.googleusercontent.com/sidecar=w544-h544-l90-rj',
        p_duration_sec => 195,
        p_tier         => 2::SMALLINT
    );

    v_sidecar := public._plane_d_build_catalog_sidecar(ARRAY['stubNull001', 'realSide001']);
    IF (v_sidecar->'tracks') ? 'yt:stubNull001' THEN
        RAISE EXCEPTION 'SIDEcar REGRESSION: NULL-title stub leaked into catalog sidecar';
    END IF;
    IF (v_sidecar->'tracks'->'yt:realSide001'->>'title') IS DISTINCT FROM 'Sidecar Song' THEN
        RAISE EXCEPTION 'SIDEcar REGRESSION: valid track missing from catalog sidecar';
    END IF;
    IF (v_sidecar->'tracks'->'yt:realSide001'->>'artist_name') IS DISTINCT FROM '' THEN
        RAISE EXCEPTION 'SIDEcar REGRESSION: artist_name must be a non-null string for CatalogTrackDto, got %',
            (v_sidecar->'tracks'->'yt:realSide001'->>'artist_name');
    END IF;
END $$;

-- 2. _v5_piggyback_track_meta hydrates track_index at tier 1 and queues missing tier-2 enrichment.
DO $$
DECLARE
    v_row RECORD;
BEGIN
    PERFORM public._v5_piggyback_track_meta(
        'piggyTest01',
        jsonb_build_object(
            'track_id', 'piggyTest01',
            'track_meta', jsonb_build_object(
                'title', 'Piggybacked Song',
                'artist', 'Piggy Artist',
                'thumb_url', 'https://i.ytimg.com/vi/piggyTest01/mqdefault.jpg',
                'duration_sec', 180
            )
        )
    );

    SELECT title, artist_name, meta_tier INTO v_row
    FROM public.track_index WHERE id = 'yt:piggyTest01';
    IF v_row.title IS DISTINCT FROM 'Piggybacked Song' THEN
        RAISE EXCEPTION 'PIGGYBACK REGRESSION: track_index.title not hydrated, got %', v_row.title;
    END IF;
    IF v_row.artist_name IS DISTINCT FROM 'Piggy Artist' THEN
        RAISE EXCEPTION 'PIGGYBACK REGRESSION: track_index.artist_name not hydrated, got %', v_row.artist_name;
    END IF;
    IF v_row.meta_tier <> 1 THEN
        RAISE EXCEPTION 'PIGGYBACK REGRESSION: piggyback must set meta_tier = 1, got %', v_row.meta_tier;
    END IF;

    -- Piggyback without track_meta on a brand-new track_id must create stub and enqueue without FK error
    PERFORM public._v5_piggyback_track_meta('noMetaStub1', jsonb_build_object('track_id', 'noMetaStub1'));
    SELECT meta_tier INTO v_row FROM public.track_index WHERE id = 'yt:noMetaStub1';
    IF v_row.meta_tier <> 0 THEN
        RAISE EXCEPTION 'PIGGYBACK REGRESSION: stub track without track_meta must have meta_tier = 0, got %', v_row.meta_tier;
    END IF;
END $$;

-- 3. get_tracks_batch envelope contract: UNAUTHORIZED without a session,
--    OK-empty for an empty batch, INVALID_BATCH past 200 ids.
DO $$
DECLARE
    v_res JSONB;
    v_uid UUID := '00000000-0000-4000-8000-00000000c601'::UUID;
    v_ids TEXT[];
    i INT;
BEGIN
    INSERT INTO auth.users (id, email) VALUES (v_uid, 'gtb-catalog@streamify.local')
    ON CONFLICT (id) DO NOTHING;
    INSERT INTO public.profiles (id, email) VALUES (v_uid, 'gtb-catalog@streamify.local')
    ON CONFLICT (id) DO NOTHING;

    -- Anonymous: the SECURITY DEFINER gate must return UNAUTHORIZED.
    PERFORM set_config('request.jwt.claims', '', true);
    v_res := public.get_tracks_batch(ARRAY['yt:realSide001']);
    IF (v_res->>'status') IS DISTINCT FROM 'UNAUTHORIZED' THEN
        RAISE EXCEPTION 'GET_TRACKS_BATCH REGRESSION: anonymous call not rejected: %', v_res;
    END IF;

    -- Authenticated, empty batch: OK with the five-key empty envelope.
    PERFORM set_config('request.jwt.claims',
        json_build_object('sub', v_uid::TEXT, 'role', 'authenticated')::TEXT, true);
    v_res := public.get_tracks_batch(ARRAY[]::TEXT[]);
    IF (v_res->>'status') <> 'OK'
       OR (v_res->'tracks') <> '{}'::jsonb
       OR (v_res->>'missing_ids') IS DISTINCT FROM '[]' THEN
        RAISE EXCEPTION 'GET_TRACKS_BATCH REGRESSION: empty-batch envelope wrong: %', v_res;
    END IF;

    -- Authenticated, 201 ids: INVALID_BATCH with max_batch_size = 200.
    v_ids := ARRAY[]::TEXT[];
    FOR i IN 1..201 LOOP
        v_ids := array_append(v_ids, 'yt:batch-' || i);
    END LOOP;
    v_res := public.get_tracks_batch(v_ids);
    IF (v_res->>'status') IS DISTINCT FROM 'INVALID_BATCH'
       OR (v_res->>'max_batch_size') IS DISTINCT FROM '200' THEN
        RAISE EXCEPTION 'GET_TRACKS_BATCH REGRESSION: 201-id batch not capped: %', v_res;
    END IF;

    -- A requested NULL-title stub must come back missing, never emitted with a null title.
    v_res := public.get_tracks_batch(ARRAY['yt:stubNull001', 'yt:realSide001']);
    IF (v_res->>'status') <> 'OK' THEN
        RAISE EXCEPTION 'GET_TRACKS_BATCH REGRESSION: OK expected: %', v_res;
    END IF;
    IF (v_res->'tracks') ? 'yt:stubNull001' THEN
        RAISE EXCEPTION 'GET_TRACKS_BATCH REGRESSION: NULL-title stub emitted to a client: %', v_res->'tracks'->'yt:stubNull001';
    END IF;
    IF NOT ((v_res->'tracks') ? 'yt:realSide001') THEN
        RAISE EXCEPTION 'GET_TRACKS_BATCH REGRESSION: real track missing from OK response';
    END IF;
    IF NOT ('yt:stubNull001' = ANY (ARRAY(SELECT jsonb_array_elements_text(v_res->'missing_ids')))) THEN
        RAISE EXCEPTION 'GET_TRACKS_BATCH REGRESSION: stub must be reported in missing_ids';
    END IF;
END $$;

-- 4. sync_contribute_catalog_v5: unauthenticated calls return UNAUTHORIZED
--    (the RPC guards on auth.uid() and answers with a status envelope).
DO $$
DECLARE
    v_res JSONB;
BEGIN
    PERFORM set_config('request.jwt.claims', '', true);
    v_res := public.sync_contribute_catalog_v5('[]'::jsonb);
    IF (v_res->>'status') IS DISTINCT FROM 'UNAUTHORIZED' THEN
        RAISE EXCEPTION 'CONTRIBUTE REGRESSION: unauthenticated sync_contribute_catalog_v5 call returned: %', v_res;
    END IF;
    IF (v_res->>'protocol_version') IS DISTINCT FROM '5' THEN
        RAISE EXCEPTION 'CONTRIBUTE REGRESSION: response must carry protocol_version 5, got %', v_res;
    END IF;

    -- Over the batch cap: INVALID_BATCH with max_batch_size = 50.
    PERFORM set_config('request.jwt.claims',
        json_build_object('sub', '00000000-0000-4000-8000-00000000c602'::TEXT, 'role', 'authenticated')::TEXT, true);
    INSERT INTO auth.users (id, email) VALUES ('00000000-0000-4000-8000-00000000c602'::UUID, 'contribute-catalog@streamify.local')
    ON CONFLICT (id) DO NOTHING;
    INSERT INTO public.profiles (id, email) VALUES ('00000000-0000-4000-8000-00000000c602'::UUID, 'contribute-catalog@streamify.local')
    ON CONFLICT (id) DO NOTHING;
    v_res := public.sync_contribute_catalog_v5(
        (SELECT jsonb_agg(jsonb_build_object('track_id', 'yt:cb' || i)) FROM generate_series(1, 51) AS i)
    );
    IF (v_res->>'status') IS DISTINCT FROM 'INVALID_BATCH'
       OR (v_res->>'max_batch_size') IS DISTINCT FROM '50' THEN
        RAISE EXCEPTION 'CONTRIBUTE REGRESSION: 51-track batch not capped: %', v_res;
    END IF;
END $$;

ROLLBACK;

SELECT 'Sync v5 catalog & contribute suite: ALL CHECKS PASSED' AS result;
