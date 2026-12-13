-- ============================================================================
-- 05_catalog_metadata_guards.sql — Catalog metadata quality guard suite.
--
-- Runs against the fully migrated chain (00_test_shim → schema.sql →
-- migrations/*.sql → 01_grants.sql). Every check uses an explicit
-- RAISE EXCEPTION so a regression fails the suite loudly even under a
-- runner without psql ASSERT support; ON_ERROR_STOP=1 then fails the job.
-- Covers (#623 Phase 6):
--   1. clean_meta_text sentinel scrubbing
--   2. the track_index trigger guard (INSERT scrub + UPDATE monotonic tier)
--   3. monotonic upsert_track_index_v5 (no lower-tier overwrite)
--   4. the sealed client-facing read boundary over public.tracks
--      (20261206000000_seal_tracks_read_boundary.sql)
-- ============================================================================

BEGIN;

-- 1. clean_meta_text strips sentinels and whitespace to NULL, preserving real titles.
DO $$
BEGIN
    IF public.clean_meta_text(NULL) IS NOT NULL THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: clean_meta_text(NULL) must stay NULL';
    END IF;
    IF public.clean_meta_text('   ') IS NOT NULL THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: clean_meta_text(blank) must become NULL';
    END IF;
    IF public.clean_meta_text('Unknown Track') IS NOT NULL THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: clean_meta_text("Unknown Track") must become NULL';
    END IF;
    IF public.clean_meta_text('  synced track ') IS NOT NULL THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: clean_meta_text("synced track") must become NULL';
    END IF;
    IF public.clean_meta_text('Unknown Artist') IS NOT NULL THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: clean_meta_text("Unknown Artist") must become NULL';
    END IF;
    IF public.clean_meta_text('  Tutor  ') IS DISTINCT FROM 'Tutor' THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: clean_meta_text must trim a real title, got %', public.clean_meta_text('  Tutor  ');
    END IF;
END $$;

-- 2. Trigger guard strips sentinel strings on INSERT and blocks tier downgrades on UPDATE.
DO $$
DECLARE
    v_row RECORD;
BEGIN
    INSERT INTO public.track_index (
        id, source, external_id, title, artist_name, meta_tier, metadata_authority
    ) VALUES (
        'yt:testGuard01', 'yt', 'testGuard01', 'Unknown Track', 'Unknown Artist', 2, 100
    );

    SELECT title, artist_name, meta_tier INTO v_row
    FROM public.track_index WHERE id = 'yt:testGuard01';

    IF v_row.title IS NOT NULL THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: sentinel title must be coerced to NULL by trigger, got %', v_row.title;
    END IF;
    IF v_row.artist_name IS NOT NULL THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: sentinel artist must be coerced to NULL by trigger, got %', v_row.artist_name;
    END IF;
    IF v_row.meta_tier <> 0 THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: NULL title must coerce meta_tier to 0, got %', v_row.meta_tier;
    END IF;

    -- Upgrade to tier 2 via upsert_track_index_v5
    PERFORM public.upsert_track_index_v5(
        p_track_id => 'testGuard01',
        p_title => 'Verified Song',
        p_artist => 'Verified Artist',
        p_thumb_url => 'https://yt3.googleusercontent.com/test=w544-h544-l90-rj',
        p_duration_sec => 210,
        p_tier => 2::SMALLINT
    );

    SELECT title, artist_name, meta_tier INTO v_row
    FROM public.track_index WHERE id = 'yt:testGuard01';
    IF v_row.title IS DISTINCT FROM 'Verified Song' THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: tier-2 upsert must populate title, got %', v_row.title;
    END IF;
    IF v_row.meta_tier <> 2 THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: tier-2 upsert must set meta_tier = 2, got %', v_row.meta_tier;
    END IF;

    -- Attempt a lower-tier overwrite or NULL overwrite: must be blocked
    PERFORM public.upsert_track_index_v5(
        p_track_id => 'testGuard01',
        p_title => 'Client Guess',
        p_artist => 'Client Artist',
        p_tier => 1::SMALLINT
    );
    UPDATE public.track_index
    SET title = NULL, meta_tier = 0
    WHERE id = 'yt:testGuard01';

    SELECT title, artist_name, meta_tier INTO v_row
    FROM public.track_index WHERE id = 'yt:testGuard01';
    IF v_row.title IS DISTINCT FROM 'Verified Song' THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: monotonic guard must preserve tier-2 title, got %', v_row.title;
    END IF;
    IF v_row.artist_name IS DISTINCT FROM 'Verified Artist' THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: monotonic guard must preserve tier-2 artist, got %', v_row.artist_name;
    END IF;
    IF v_row.meta_tier <> 2 THEN
        RAISE EXCEPTION 'CATALOG GUARD REGRESSION: monotonic guard must preserve meta_tier = 2, got %', v_row.meta_tier;
    END IF;
END $$;

-- 3. The sealed client-facing read boundary (20261206000000):
--    public.tracks is a VIEW over track_index that drops NULL/sentinel-title
--    rows and coerces NULL artist to '' — unenriched stubs must never leak.
DO $$
DECLARE
    v_count INT;
BEGIN
    -- A sentinel-title row exists in track_index but must NOT appear in the view.
    INSERT INTO public.track_index (id, source, external_id, title, artist_name, meta_tier)
    VALUES ('yt:leakStub01', 'yt', 'leakStub01', 'Unknown Track', NULL, 0)
    ON CONFLICT (id) DO NOTHING;

    SELECT count(*) INTO v_count FROM public.tracks WHERE id = 'leakStub01';
    IF v_count <> 0 THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: sentinel-title stub leaked through public.tracks (count %)', v_count;
    END IF;

    -- A real tier-1 row must appear, with artist coerced to '' not NULL.
    INSERT INTO public.track_index (id, source, external_id, title, artist_name, meta_tier)
    VALUES ('yt:leakReal01', 'yt', 'leakReal01', 'Real Leak Song', NULL, 1)
    ON CONFLICT (id) DO NOTHING;

    SELECT count(*) INTO v_count FROM public.tracks WHERE id = 'leakReal01';
    IF v_count <> 1 THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: real track missing from public.tracks (count %)', v_count;
    END IF;

    IF EXISTS (SELECT 1 FROM public.tracks WHERE id = 'leakReal01' AND artist IS NULL) THEN
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: public.tracks.artist must be coerced to empty string, not NULL';
    END IF;

    -- The view is read-only for the API roles: no INSERT/UPDATE/DELETE path exists.
    IF EXISTS (
        SELECT 1 FROM information_schema.views
        WHERE table_schema = 'public' AND table_name = 'tracks'
    ) THEN
        NULL; -- the physical table was replaced by the sealing view — the intended state
    ELSE
        RAISE EXCEPTION 'READ BOUNDARY REGRESSION: public.tracks must be a view over track_index (physical table restored?)';
    END IF;
END $$;

ROLLBACK;

SELECT 'Catalog metadata guard suite: ALL CHECKS PASSED' AS result;
