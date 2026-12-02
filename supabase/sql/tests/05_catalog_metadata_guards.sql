-- 05_catalog_metadata_guards.sql
-- Regression tests for Phase 1 track_index sentinel scrubbing, trigger guard, and monotonic upsert_track_index_v5.

BEGIN;

-- 1. clean_meta_text strips sentinels and whitespace to NULL, preserving real titles.
DO $$
BEGIN
    ASSERT public.clean_meta_text(NULL) IS NULL, 'NULL must remain NULL';
    ASSERT public.clean_meta_text('   ') IS NULL, 'Blank must become NULL';
    ASSERT public.clean_meta_text('Unknown Track') IS NULL, 'Unknown Track must become NULL';
    ASSERT public.clean_meta_text('  synced track ') IS NULL, 'Synced Track must become NULL';
    ASSERT public.clean_meta_text('Unknown Artist') IS NULL, 'Unknown Artist must become NULL';
    ASSERT public.clean_meta_text('  Tutor  ') = 'Tutor', 'Real title must be trimmed';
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

    ASSERT v_row.title IS NULL, 'Sentinel title must be coerced to NULL by trigger';
    ASSERT v_row.artist_name IS NULL, 'Sentinel artist must be coerced to NULL by trigger';
    ASSERT v_row.meta_tier = 0, 'NULL title must coerce meta_tier to 0';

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
    ASSERT v_row.title = 'Verified Song', 'Tier 2 upsert must populate title';
    ASSERT v_row.meta_tier = 2, 'Tier 2 upsert must set meta_tier = 2';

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
    ASSERT v_row.title = 'Verified Song', 'Monotonic guard must preserve tier 2 title';
    ASSERT v_row.artist_name = 'Verified Artist', 'Monotonic guard must preserve tier 2 artist';
    ASSERT v_row.meta_tier = 2, 'Monotonic guard must preserve meta_tier = 2';
END $$;

ROLLBACK;
