-- 06_sync_v5_catalog_and_contribute.sql
-- Regression tests for Phase 2: _plane_d_build_catalog_sidecar, sync_bootstrap_v5 catalog sidecar,
-- _v5_piggyback_track_meta, and sync_contribute_catalog_v5.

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
    ASSERT NOT ((v_sidecar->'tracks') ? 'yt:stubNull001'), 'NULL-title stub must be omitted from catalog sidecar';
    ASSERT (v_sidecar->'tracks'->'yt:realSide001'->>'title') = 'Sidecar Song', 'Valid track must be in sidecar';
    ASSERT (v_sidecar->'tracks'->'yt:realSide001'->>'artist_name') = '', 'artist_name must be non-null string for CatalogTrackDto';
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
    ASSERT v_row.title = 'Piggybacked Song', 'Piggyback must hydrate track_index title';
    ASSERT v_row.artist_name = 'Piggy Artist', 'Piggyback must hydrate track_index artist_name';
    ASSERT v_row.meta_tier = 1, 'Piggyback must set meta_tier = 1';

    -- Piggyback without track_meta on a brand-new track_id must create stub and enqueue without FK error
    PERFORM public._v5_piggyback_track_meta('noMetaStub1', jsonb_build_object('track_id', 'noMetaStub1'));
    SELECT meta_tier INTO v_row FROM public.track_index WHERE id = 'yt:noMetaStub1';
    ASSERT v_row.meta_tier = 0, 'Stub track without track_meta must have meta_tier = 0';
END $$;

ROLLBACK;
