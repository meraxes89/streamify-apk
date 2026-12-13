-- Phase 0: Seal client-facing track read boundary so unenriched NULL/sentinel rows
-- in track_index never leak to released or new clients over public.tracks or get_tracks_batch.

CREATE OR REPLACE VIEW public.tracks AS
SELECT
    external_id AS id,
    public.clean_meta_text(title) AS title,
    COALESCE(public.clean_meta_text(artist_name), '') AS artist,
    album_name AS album,
    duration_sec,
    thumb_url AS cover_url,
    0 AS play_count,
    0 AS like_count,
    created_at,
    NULL::uuid AS created_by
FROM public.track_index
WHERE source = 'yt'::text
  AND public.clean_meta_text(title) IS NOT NULL;

-- The physical table's Supabase-default privileges do not carry over to the
-- view that replaces it (matching the v_user_listening_daily grant in Plane B):
-- without this, every authenticated /rest/v1/tracks read is permission-denied.
GRANT SELECT ON public.tracks TO anon, authenticated, service_role;

CREATE OR REPLACE FUNCTION public.get_tracks_batch(
    p_track_ids text[],
    p_known_versions jsonb DEFAULT '{}'::jsonb,
    p_enqueue_missing boolean DEFAULT true
)
RETURNS jsonb
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
    v_user_id       UUID := auth.uid();
    v_raw           TEXT;
    v_norm          RECORD;
    v_tracks        JSONB := '{}'::jsonb;
    v_aliases       JSONB := '{}'::jsonb;
    v_unchanged     TEXT[] := '{}';
    v_missing       TEXT[] := '{}';
    v_row           RECORD;
    v_clean_title   TEXT;
    v_known_ver     BIGINT;
    v_can_enqueue   BOOLEAN := FALSE;
BEGIN
    IF v_user_id IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_track_ids IS NULL OR COALESCE(array_length(p_track_ids, 1), 0) = 0 THEN
        RETURN jsonb_build_object(
            'status', 'OK',
            'tracks', '{}'::jsonb,
            'id_aliases', '{}'::jsonb,
            'unchanged_ids', '[]'::jsonb,
            'missing_ids', '[]'::jsonb
        );
    END IF;

    IF array_length(p_track_ids, 1) > 200 THEN
        RETURN jsonb_build_object('status', 'INVALID_BATCH', 'max_batch_size', 200);
    END IF;

    IF COALESCE(p_enqueue_missing, TRUE) THEN
        v_can_enqueue := public.track_ingest_allowed();
    END IF;

    FOREACH v_raw IN ARRAY p_track_ids LOOP
        SELECT * INTO v_norm FROM public._plane_d_normalize_track_id(v_raw);
        IF NOT FOUND THEN
            CONTINUE;
        END IF;

        IF v_raw <> v_norm.canonical_id THEN
            v_aliases := v_aliases || jsonb_build_object(v_raw, v_norm.canonical_id);
        END IF;

        SELECT
            id, source, external_id, title, artist_name, album_name,
            artist_id, album_id, duration_sec, thumb_url,
            metadata_authority, metadata_quality, enrichment_status, catalog_version, enriched_at
        INTO v_row
        FROM public.track_index
        WHERE id = v_norm.canonical_id;

        IF NOT FOUND THEN
            v_missing := array_append(v_missing, v_norm.canonical_id);
            IF v_can_enqueue THEN
                INSERT INTO public.track_index (
                    id, source, external_id, title, artist_name,
                    metadata_authority, metadata_quality, enrichment_status, catalog_version
                ) VALUES (
                    v_norm.canonical_id, v_norm.source, v_norm.external_id,
                    NULL, NULL, 0, 0, 'pending', 1
                ) ON CONFLICT (id) DO NOTHING;

                INSERT INTO public.catalog_enrichment_queue (track_id, source, external_id, priority, reason)
                VALUES (v_norm.canonical_id, v_norm.source, v_norm.external_id, 80, 'get_tracks_batch_missing')
                ON CONFLICT (track_id) DO NOTHING;
            END IF;
            CONTINUE;
        END IF;

        v_clean_title := public.clean_meta_text(v_row.title);
        IF v_clean_title IS NULL THEN
            v_missing := array_append(v_missing, v_norm.canonical_id);
            IF v_can_enqueue THEN
                INSERT INTO public.catalog_enrichment_queue (track_id, source, external_id, priority, reason)
                VALUES (v_norm.canonical_id, v_norm.source, v_norm.external_id, 80, 'get_tracks_batch_missing')
                ON CONFLICT (track_id) DO NOTHING;
            END IF;
            CONTINUE;
        END IF;

        v_known_ver := COALESCE(
            public._v5_try_parse_bigint(p_known_versions->>v_norm.canonical_id),
            public._v5_try_parse_bigint(p_known_versions->>v_raw)
        );

        IF v_known_ver IS NOT NULL AND v_known_ver = v_row.catalog_version THEN
            v_unchanged := array_append(v_unchanged, v_row.id);
            CONTINUE;
        END IF;

        v_tracks := v_tracks || jsonb_build_object(
            v_row.id,
            jsonb_build_object(
                'id', v_row.id,
                'source', v_row.source,
                'external_id', v_row.external_id,
                'title', v_clean_title,
                'artist_name', COALESCE(public.clean_meta_text(v_row.artist_name), ''),
                'album_name', v_row.album_name,
                'artist_id', v_row.artist_id,
                'album_id', v_row.album_id,
                'duration_sec', v_row.duration_sec,
                'thumb_url', v_row.thumb_url,
                'metadata_authority', v_row.metadata_authority,
                'metadata_quality', v_row.metadata_quality,
                'enrichment_status', v_row.enrichment_status,
                'catalog_version', v_row.catalog_version,
                'enriched_at', v_row.enriched_at
            )
        );
    END LOOP;

    RETURN jsonb_build_object(
        'status', 'OK',
        'tracks', v_tracks,
        'id_aliases', v_aliases,
        'unchanged_ids', to_jsonb(v_unchanged),
        'missing_ids', to_jsonb(v_missing)
    );
END;
$function$;
