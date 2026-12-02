-- Phase 2: Populate catalog.tracks in sync_bootstrap_v5, piggyback track_meta in sync_push_v5,
-- and add sync_contribute_catalog_v5 for client-contributed self-healing (#466 / Sync v5 Catalog).

-- 1. Harden _plane_d_build_catalog_sidecar so CatalogTrackDto never receives NULL title or artist_name.
CREATE OR REPLACE FUNCTION public._plane_d_build_catalog_sidecar(p_raw_track_ids text[])
 RETURNS jsonb
 LANGUAGE sql
 STABLE SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
    WITH distinct_ids AS (
        SELECT DISTINCT unnest(COALESCE(p_raw_track_ids, '{}'::TEXT[])) AS raw_id
    ),
    resolved AS (
        SELECT DISTINCT
            t.id,
            t.source,
            t.external_id,
            public.clean_meta_text(t.title) AS title,
            COALESCE(public.clean_meta_text(t.artist_name), '') AS artist_name,
            public.clean_meta_text(t.album_name) AS album_name,
            t.artist_id,
            t.album_id,
            t.duration_sec,
            NULLIF(btrim(t.thumb_url), '') AS thumb_url,
            t.metadata_authority,
            t.metadata_quality,
            t.enrichment_status,
            t.catalog_version
        FROM distinct_ids d
        CROSS JOIN LATERAL public._plane_d_normalize_track_id(d.raw_id) n
        JOIN public.track_index t ON t.id = n.canonical_id
        WHERE public.clean_meta_text(t.title) IS NOT NULL
    )
    SELECT jsonb_build_object(
        'tracks',
        COALESCE((
            SELECT jsonb_object_agg(
                r.id,
                jsonb_build_object(
                    'id', r.id,
                    'source', r.source,
                    'external_id', r.external_id,
                    'title', r.title,
                    'artist_name', r.artist_name,
                    'album_name', r.album_name,
                    'artist_id', r.artist_id,
                    'album_id', r.album_id,
                    'duration_sec', r.duration_sec,
                    'thumb_url', r.thumb_url,
                    'metadata_authority', r.metadata_authority,
                    'metadata_quality', r.metadata_quality,
                    'enrichment_status', r.enrichment_status,
                    'catalog_version', r.catalog_version
                )
            )
            FROM resolved r
        ), '{}'::jsonb)
    );
$function$;

-- 2. Internal helper for sync_push_v5: piggyback track_meta into track_index (tier 1)
--    and only enqueue into catalog_enrichment_queue if meta_tier < 2.
CREATE OR REPLACE FUNCTION public._v5_piggyback_track_meta(
    p_track_id TEXT,
    p_payload  JSONB
)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $$
DECLARE
    v_meta   JSONB;
    v_norm   RECORD;
    v_tier   SMALLINT := 0;
    v_dur    BIGINT;
BEGIN
    v_meta := COALESCE(
        CASE WHEN jsonb_typeof(p_payload->'track_meta') = 'object' THEN p_payload->'track_meta' END,
        CASE WHEN jsonb_typeof(p_payload->'metadata')   = 'object' THEN p_payload->'metadata' END,
        CASE WHEN jsonb_typeof(p_payload->'snapshot')   = 'object' THEN p_payload->'snapshot' END
    );

    IF v_meta IS NOT NULL THEN
        v_dur := public._v5_try_parse_bigint(COALESCE(v_meta->>'duration_sec', v_meta->>'duration_seconds'));
        PERFORM public.upsert_track_index_v5(
            p_track_id     => p_track_id,
            p_title        => v_meta->>'title',
            p_artist       => COALESCE(v_meta->>'artist_name', v_meta->>'artist'),
            p_album        => COALESCE(v_meta->>'album_name', v_meta->>'album'),
            p_thumb_url    => COALESCE(v_meta->>'thumb_url', v_meta->>'cover_url', v_meta->>'thumbnail'),
            p_duration_sec => CASE WHEN v_dur BETWEEN 1 AND 86400 THEN v_dur::INT ELSE NULL END,
            p_tier         => 1::SMALLINT
        );
    END IF;

    SELECT * INTO v_norm FROM public._plane_d_normalize_track_id(p_track_id);
    IF NOT FOUND THEN
        RETURN;
    END IF;

    -- Ensure stub row exists in track_index before inserting into catalog_enrichment_queue (FK).
    INSERT INTO public.track_index (
        id, source, external_id, title, artist_name,
        metadata_authority, meta_tier, enrichment_status, catalog_version, updated_at
    ) VALUES (
        v_norm.canonical_id, v_norm.source, v_norm.external_id, NULL, NULL,
        0, 0, 'pending', 1, now()
    )
    ON CONFLICT (id) DO NOTHING;

    SELECT meta_tier INTO v_tier FROM public.track_index WHERE id = v_norm.canonical_id;
    IF COALESCE(v_tier, 0) < 2 THEN
        INSERT INTO public.catalog_enrichment_queue (track_id, source, external_id, priority, reason)
        VALUES (
            v_norm.canonical_id,
            v_norm.source,
            v_norm.external_id,
            CASE WHEN COALESCE(v_tier, 0) = 0 THEN 100 ELSE 50 END,
            CASE WHEN COALESCE(v_tier, 0) = 0 THEN 'missing_metadata' ELSE 'verify_hint' END
        )
        ON CONFLICT (track_id) DO NOTHING;
    END IF;
END;
$$;

-- 3. Populate catalog.tracks inside sync_bootstrap_v5 (same single-roundtrip sidecar as sync_pull_v5).
CREATE OR REPLACE FUNCTION public.sync_bootstrap_v5(
    p_page_token      JSONB DEFAULT NULL,
    p_page_size       INT DEFAULT 500,
    p_include_catalog BOOLEAN DEFAULT TRUE
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_user_id       UUID := auth.uid();
    v_page_size     INT := LEAST(GREATEST(COALESCE(p_page_size, 500), 1), 1000);
    v_snapshot_rev  BIGINT;
    v_table_idx     INT := 0;
    v_after_key     TEXT := '';
    v_remaining     INT;
    v_rows          JSONB := '[]'::jsonb;
    v_chunk         JSONB;
    v_chunk_count   INT;
    v_last_key      TEXT;
    v_has_more      BOOLEAN := FALSE;
    v_next_token    JSONB := NULL;
    v_track_ids     TEXT[] := '{}';
    v_catalog       JSONB := jsonb_build_object('tracks', '{}'::jsonb);
    v_server_now_ms BIGINT := (EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT;
BEGIN
    IF v_user_id IS NULL THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'UNAUTHORIZED');
    END IF;

    IF p_page_token IS NULL THEN
        SELECT COALESCE(head_rev, 0) INTO v_snapshot_rev
        FROM public.user_sync_state WHERE user_id = v_user_id;
        v_snapshot_rev := COALESCE(v_snapshot_rev, 0);
    ELSE
        IF (p_page_token ? 'snapshot_rev' AND p_page_token->>'snapshot_rev' IS NOT NULL
            AND public._v5_try_parse_bigint(p_page_token->>'snapshot_rev') IS NULL)
           OR (p_page_token ? 'table_idx' AND p_page_token->>'table_idx' IS NOT NULL
            AND public._v5_try_parse_bigint(p_page_token->>'table_idx') IS NULL)
        THEN
            RETURN jsonb_build_object('protocol_version', 5, 'status', 'INVALID_CURSOR');
        END IF;
        v_snapshot_rev := COALESCE(public._v5_try_parse_bigint(p_page_token->>'snapshot_rev'), 0);
        v_table_idx    := LEAST(GREATEST(COALESCE(public._v5_try_parse_bigint(p_page_token->>'table_idx'), 0), 0), 7)::INT;
        v_after_key    := COALESCE(p_page_token->>'after_key', '');
    END IF;

    v_remaining := v_page_size;

    WHILE v_table_idx <= 6 AND v_remaining > 0 LOOP
        v_chunk := '[]'::jsonb;
        v_chunk_count := 0;
        v_last_key := NULL;

        IF v_table_idx = 0 THEN
            WITH q AS (
                SELECT id::TEXT AS k, name, description, cover_url, is_public, created_at, modified_hlc, modified_by
                FROM public.playlists
                WHERE user_id = v_user_id AND NOT deleted AND (id::TEXT COLLATE "C") > (v_after_key COLLATE "C")
                ORDER BY id::TEXT COLLATE "C" ASC
                LIMIT v_remaining + 1
            ), p AS (SELECT * FROM q LIMIT v_remaining)
            SELECT COALESCE(jsonb_agg(jsonb_build_object(
                'entity_type', 'playlist', 'entity_key', p.k,
                'hlc', p.modified_hlc::TEXT, 'modified_by', p.modified_by,
                'payload', jsonb_build_object('id', p.k, 'name', p.name, 'description', p.description, 'cover_url', p.cover_url, 'is_public', p.is_public, 'created_at', p.created_at)
            ) ORDER BY p.k COLLATE "C" ASC), '[]'::jsonb), COUNT(*), MAX(p.k), (SELECT COUNT(*) > v_remaining FROM q)
            INTO v_chunk, v_chunk_count, v_last_key, v_has_more FROM p;

        ELSIF v_table_idx = 1 THEN
            WITH q AS (
                SELECT (playlist_id::TEXT || ':' || track_id) AS k, playlist_id::TEXT AS pid, track_id, sort_key, added_at, modified_hlc, modified_by
                FROM public.playlist_tracks
                WHERE user_id = v_user_id AND NOT deleted AND ((playlist_id::TEXT || ':' || track_id) COLLATE "C") > (v_after_key COLLATE "C")
                ORDER BY (playlist_id::TEXT || ':' || track_id) COLLATE "C" ASC
                LIMIT v_remaining + 1
            ), p AS (SELECT * FROM q LIMIT v_remaining)
            SELECT COALESCE(jsonb_agg(jsonb_build_object(
                'entity_type', 'playlist_track', 'entity_key', p.k,
                'hlc', p.modified_hlc::TEXT, 'modified_by', p.modified_by,
                'payload', jsonb_build_object('playlist_id', p.pid, 'track_id', p.track_id, 'sort_key', p.sort_key, 'added_at', p.added_at)
            ) ORDER BY p.k COLLATE "C" ASC), '[]'::jsonb), COUNT(*), MAX(p.k), (SELECT COUNT(*) > v_remaining FROM q)
            INTO v_chunk, v_chunk_count, v_last_key, v_has_more FROM p;

        ELSIF v_table_idx = 2 THEN
            WITH q AS (
                SELECT track_id AS k, created_at, modified_hlc, modified_by
                FROM public.user_likes
                WHERE user_id = v_user_id AND NOT deleted AND (track_id COLLATE "C") > (v_after_key COLLATE "C")
                ORDER BY track_id COLLATE "C" ASC
                LIMIT v_remaining + 1
            ), p AS (SELECT * FROM q LIMIT v_remaining)
            SELECT COALESCE(jsonb_agg(jsonb_build_object(
                'entity_type', 'user_like', 'entity_key', p.k,
                'hlc', p.modified_hlc::TEXT, 'modified_by', p.modified_by,
                'payload', jsonb_build_object('track_id', p.k, 'liked_at', p.created_at)
            ) ORDER BY p.k COLLATE "C" ASC), '[]'::jsonb), COUNT(*), MAX(p.k), (SELECT COUNT(*) > v_remaining FROM q)
            INTO v_chunk, v_chunk_count, v_last_key, v_has_more FROM p;

        ELSIF v_table_idx = 3 THEN
            WITH q AS (
                SELECT track_id AS k, added_at, source, metadata, modified_hlc, modified_by
                FROM public.user_library_tracks
                WHERE user_id = v_user_id AND NOT deleted AND (track_id COLLATE "C") > (v_after_key COLLATE "C")
                ORDER BY track_id COLLATE "C" ASC
                LIMIT v_remaining + 1
            ), p AS (SELECT * FROM q LIMIT v_remaining)
            SELECT COALESCE(jsonb_agg(jsonb_build_object(
                'entity_type', 'user_library_track', 'entity_key', p.k,
                'hlc', p.modified_hlc::TEXT, 'modified_by', p.modified_by,
                'payload', jsonb_build_object('track_id', p.k, 'added_at', p.added_at, 'source', p.source, 'metadata', p.metadata)
            ) ORDER BY p.k COLLATE "C" ASC), '[]'::jsonb), COUNT(*), MAX(p.k), (SELECT COUNT(*) > v_remaining FROM q)
            INTO v_chunk, v_chunk_count, v_last_key, v_has_more FROM p;

        ELSIF v_table_idx = 4 THEN
            WITH q AS (
                SELECT (item_type || ':' || item_id) AS k, item_type, item_id, created_at, metadata, modified_hlc, modified_by
                FROM public.user_item_favorites
                WHERE user_id = v_user_id AND NOT deleted AND ((item_type || ':' || item_id) COLLATE "C") > (v_after_key COLLATE "C")
                ORDER BY (item_type || ':' || item_id) COLLATE "C" ASC
                LIMIT v_remaining + 1
            ), p AS (SELECT * FROM q LIMIT v_remaining)
            SELECT COALESCE(jsonb_agg(jsonb_build_object(
                'entity_type', 'user_item_favorite', 'entity_key', p.k,
                'hlc', p.modified_hlc::TEXT, 'modified_by', p.modified_by,
                'payload', jsonb_build_object('item_type', p.item_type, 'item_id', p.item_id, 'favorited_at', p.created_at, 'metadata', p.metadata)
            ) ORDER BY p.k COLLATE "C" ASC), '[]'::jsonb), COUNT(*), MAX(p.k), (SELECT COUNT(*) > v_remaining FROM q)
            INTO v_chunk, v_chunk_count, v_last_key, v_has_more FROM p;

        ELSIF v_table_idx = 5 THEN
            WITH q AS (
                SELECT kv.key AS k, kv.value AS val,
                       COALESCE((us.key_hlcs -> kv.key ->> 'hlc'), us.modified_hlc::TEXT) AS hlc,
                       COALESCE((us.key_hlcs -> kv.key ->> 'by'), us.modified_by) AS modified_by
                FROM public.user_settings us
                CROSS JOIN LATERAL jsonb_each(us.settings) AS kv(key, value)
                WHERE us.user_id = v_user_id
                  AND COALESCE((us.key_hlcs -> kv.key ->> 'deleted')::BOOLEAN, false) = false
                  AND (kv.key COLLATE "C") > (v_after_key COLLATE "C")
                ORDER BY kv.key COLLATE "C" ASC
                LIMIT v_remaining + 1
            ), p AS (SELECT * FROM q LIMIT v_remaining)
            SELECT COALESCE(jsonb_agg(jsonb_build_object(
                'entity_type', 'user_setting', 'entity_key', p.k,
                'hlc', p.hlc, 'modified_by', p.modified_by,
                'payload', jsonb_build_object('key', p.k, 'value', p.val)
            ) ORDER BY p.k COLLATE "C" ASC), '[]'::jsonb), COUNT(*), MAX(p.k), (SELECT COUNT(*) > v_remaining FROM q)
            INTO v_chunk, v_chunk_count, v_last_key, v_has_more FROM p;

        ELSIF v_table_idx = 6 THEN
            WITH q AS (
                SELECT episode_id AS k, podcast_id, position_ms, duration_ms, completed, played_at, modified_hlc, modified_by
                FROM public.user_podcast_episode_state
                WHERE user_id = v_user_id AND NOT deleted AND (episode_id COLLATE "C") > (v_after_key COLLATE "C")
                ORDER BY episode_id COLLATE "C" ASC
                LIMIT v_remaining + 1
            ), p AS (SELECT * FROM q LIMIT v_remaining)
            SELECT COALESCE(jsonb_agg(jsonb_build_object(
                'entity_type', 'user_podcast_episode_state', 'entity_key', p.k,
                'hlc', p.modified_hlc::TEXT, 'modified_by', p.modified_by,
                'payload', jsonb_build_object('episode_id', p.k, 'podcast_id', p.podcast_id, 'position_ms', p.position_ms, 'duration_ms', p.duration_ms, 'completed', p.completed, 'played_at', p.played_at)
            ) ORDER BY p.k COLLATE "C" ASC), '[]'::jsonb), COUNT(*), MAX(p.k), (SELECT COUNT(*) > v_remaining FROM q)
            INTO v_chunk, v_chunk_count, v_last_key, v_has_more FROM p;
        END IF;

        v_rows      := v_rows || v_chunk;
        v_remaining := v_remaining - v_chunk_count;

        IF v_has_more THEN
            v_next_token := jsonb_build_object(
                'snapshot_rev', v_snapshot_rev::TEXT,
                'table_idx', v_table_idx,
                'after_key', v_last_key
            );
            EXIT;
        ELSE
            v_table_idx := v_table_idx + 1;
            v_after_key := '';
        END IF;
    END LOOP;

    IF COALESCE(p_include_catalog, TRUE) AND jsonb_array_length(v_rows) > 0 THEN
        SELECT COALESCE(
            array_agg(DISTINCT (elem->'payload'->>'track_id')) FILTER (
                WHERE (elem->>'entity_type') IN ('user_like', 'user_library_track', 'playlist_track')
                  AND (elem->'payload'->>'track_id') IS NOT NULL
            ),
            '{}'::TEXT[]
        )
        INTO v_track_ids
        FROM jsonb_array_elements(v_rows) AS elem;

        IF COALESCE(array_length(v_track_ids, 1), 0) > 0 THEN
            v_catalog := public._plane_d_build_catalog_sidecar(v_track_ids);
        END IF;
    END IF;

    RETURN jsonb_build_object(
        'protocol_version', 5,
        'status', 'OK',
        'server_time_ms', v_server_now_ms::TEXT,
        'snapshot_rev', v_snapshot_rev::TEXT,
        'has_more', v_has_more,
        'next_page_token', v_next_token,
        'rows', v_rows,
        'catalog', v_catalog
    );
END;
$$;

-- 4. Update sync_push_v5 to piggyback track_meta on user_like, user_library_track, and playlist_track upserts.
CREATE OR REPLACE FUNCTION public.sync_push_v5(
    p_device_id TEXT,
    p_mutations JSONB
)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_user_id        UUID := auth.uid();
    v_device_id      TEXT := btrim(COALESCE(p_device_id, ''));
    v_server_now_ms  BIGINT := (EXTRACT(EPOCH FROM clock_timestamp()) * 1000)::BIGINT;
    v_max_future_ms  CONSTANT BIGINT := 300000;
    v_head_rev       BIGINT;
    v_own_rev        BIGINT := NULL;
    v_mut            JSONB;
    v_mut_id         UUID;
    v_entity_type    TEXT;
    v_entity_key     TEXT;
    v_op             TEXT;
    v_hlc            BIGINT;
    v_hlc_ms         BIGINT;
    v_payload        JSONB;
    v_existing_mut   RECORD;
    v_applied        BOOLEAN;
    v_cur_hlc        BIGINT;
    v_cur_by         TEXT;
    v_results        JSONB := '[]'::jsonb;
    v_track_id       TEXT;
    v_item_type      TEXT;
    v_item_id        TEXT;
    v_playlist_id    UUID;
    v_playlist_name  TEXT;
    v_sort_key       TEXT;
    v_setting_key    TEXT;
    v_setting_meta   JSONB;
    v_episode_id     TEXT;
    v_podcast_id     TEXT;
    v_pos_ms         BIGINT;
    v_dur_ms         BIGINT;
    v_ts             TIMESTAMPTZ;
    v_parent_deleted BOOLEAN;
    v_bool           BOOLEAN;
BEGIN
    IF v_user_id IS NULL THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'UNAUTHORIZED');
    END IF;

    IF char_length(v_device_id) NOT BETWEEN 1 AND 128 THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'INVALID_DEVICE_ID');
    END IF;

    IF public._plane_c_is_device_revoked(v_user_id, v_device_id) THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'DEVICE_REVOKED');
    END IF;

    IF p_mutations IS NULL OR jsonb_typeof(p_mutations) <> 'array' THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'INVALID_BATCH');
    END IF;

    IF jsonb_array_length(p_mutations) > 200 THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'BATCH_TOO_LARGE', 'max_batch_size', 200);
    END IF;

    INSERT INTO public.user_sync_state (user_id, head_rev, min_available_rev)
    VALUES (v_user_id, 0, 0)
    ON CONFLICT (user_id) DO NOTHING;

    SELECT head_rev INTO v_head_rev
    FROM public.user_sync_state
    WHERE user_id = v_user_id
    FOR UPDATE;

    IF public._plane_c_is_device_revoked(v_user_id, v_device_id) THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'DEVICE_REVOKED');
    END IF;

    FOR v_mut IN SELECT value FROM jsonb_array_elements(p_mutations) LOOP
        v_hlc := public._v5_try_parse_bigint(v_mut->>'hlc');

        IF (v_mut->>'mutation_id') IS NULL
           OR (v_mut->>'mutation_id') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
           OR v_hlc IS NULL
           OR (v_mut->>'op') NOT IN ('upsert', 'delete')
           OR (v_mut->>'entity_type') NOT IN (
                'user_like', 'user_library_track', 'user_item_favorite',
                'playlist', 'playlist_track', 'user_setting', 'user_podcast_episode_state'
              )
           OR (v_mut->'payload') IS NULL
           OR jsonb_typeof(v_mut->'payload') <> 'object'
        THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', COALESCE(v_mut->>'mutation_id', ''),
                'status', 'rejected',
                'error_code', 'INVALID_PAYLOAD'
            );
            CONTINUE;
        END IF;

        v_mut_id      := (v_mut->>'mutation_id')::UUID;
        v_entity_type := v_mut->>'entity_type';
        v_entity_key  := COALESCE(v_mut->>'entity_key', '');
        v_op          := v_mut->>'op';
        v_hlc_ms      := (v_hlc >> 22);
        v_payload     := v_mut->'payload';

        SELECT status, assigned_rev INTO v_existing_mut
        FROM public.sync_mutations_applied
        WHERE user_id = v_user_id AND mutation_id = v_mut_id;

        IF FOUND THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'duplicate',
                'rev', CASE WHEN v_existing_mut.assigned_rev IS NOT NULL
                            THEN v_existing_mut.assigned_rev::TEXT ELSE NULL END
            );
            CONTINUE;
        END IF;

        IF v_hlc <= 0 OR v_hlc_ms > (v_server_now_ms + v_max_future_ms) THEN
            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'rejected',
                'error_code', 'CLOCK_SKEW_EXCESSIVE',
                'server_time_ms', v_server_now_ms::TEXT
            );
            CONTINUE;
        END IF;

        v_applied := FALSE;
        v_cur_hlc := NULL;
        v_cur_by  := NULL;

        IF v_entity_type = 'user_like' THEN
            v_track_id := v_payload->>'track_id';
            IF v_track_id IS NULL OR char_length(v_track_id) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            v_ts := public._v5_try_parse_timestamptz(COALESCE(v_payload->>'liked_at', v_payload->>'created_at'));
            IF (v_payload ? 'liked_at' OR v_payload ? 'created_at') AND v_ts IS NULL
               AND COALESCE(v_payload->>'liked_at', v_payload->>'created_at') IS NOT NULL THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            v_ts := COALESCE(v_ts, now());
            v_entity_key := v_track_id;

            IF v_op = 'upsert' THEN
                PERFORM public._v5_piggyback_track_meta(v_track_id, v_payload);
            END IF;

            INSERT INTO public.user_likes (
                user_id, track_id, created_at, deleted, deleted_at, modified_hlc, modified_by, updated_at
            ) VALUES (
                v_user_id, v_track_id, v_ts, (v_op = 'delete'),
                CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                v_hlc, v_device_id, now()
            )
            ON CONFLICT (user_id, track_id) DO UPDATE SET
                created_at   = CASE WHEN v_op = 'upsert' THEN COALESCE(public._v5_try_parse_timestamptz(COALESCE(v_payload->>'liked_at', v_payload->>'created_at')), user_likes.created_at) ELSE user_likes.created_at END,
                deleted      = (v_op = 'delete'),
                deleted_at   = CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                updated_at   = now()
            WHERE (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (user_likes.modified_hlc, user_likes.modified_by)
            RETURNING TRUE INTO v_applied;

            IF NOT COALESCE(v_applied, FALSE) THEN
                SELECT modified_hlc, modified_by INTO v_cur_hlc, v_cur_by
                FROM public.user_likes WHERE user_id = v_user_id AND track_id = v_track_id;
            END IF;

            v_payload := jsonb_build_object('track_id', v_track_id) ||
                         CASE WHEN v_op = 'upsert' THEN jsonb_build_object('liked_at', v_ts) ELSE '{}'::jsonb END;

        ELSIF v_entity_type = 'user_library_track' THEN
            v_track_id := v_payload->>'track_id';
            IF v_track_id IS NULL OR char_length(v_track_id) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            v_ts := COALESCE(public._v5_try_parse_timestamptz(v_payload->>'added_at'), now());
            v_entity_key := v_track_id;

            IF v_op = 'upsert' THEN
                PERFORM public._v5_piggyback_track_meta(v_track_id, v_payload);
            END IF;

            INSERT INTO public.user_library_tracks (
                user_id, track_id, added_at, source, metadata, deleted, deleted_at, modified_hlc, modified_by, updated_at
            ) VALUES (
                v_user_id, v_track_id, v_ts,
                COALESCE(NULLIF(btrim(v_payload->>'source'), ''), 'library'),
                COALESCE(CASE WHEN jsonb_typeof(v_payload->'metadata') = 'object' THEN v_payload->'metadata' END, '{}'::jsonb),
                (v_op = 'delete'), CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                v_hlc, v_device_id, now()
            )
            ON CONFLICT (user_id, track_id) DO UPDATE SET
                added_at     = CASE WHEN v_op = 'upsert' THEN COALESCE(public._v5_try_parse_timestamptz(v_payload->>'added_at'), user_library_tracks.added_at) ELSE user_library_tracks.added_at END,
                source       = CASE WHEN v_op = 'upsert' THEN COALESCE(NULLIF(btrim(v_payload->>'source'), ''), user_library_tracks.source) ELSE user_library_tracks.source END,
                metadata     = CASE WHEN v_op = 'upsert' AND jsonb_typeof(v_payload->'metadata') = 'object' THEN v_payload->'metadata' ELSE user_library_tracks.metadata END,
                deleted      = (v_op = 'delete'),
                deleted_at   = CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                updated_at   = now()
            WHERE (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (user_library_tracks.modified_hlc, user_library_tracks.modified_by)
            RETURNING TRUE INTO v_applied;

            IF NOT COALESCE(v_applied, FALSE) THEN
                SELECT modified_hlc, modified_by INTO v_cur_hlc, v_cur_by
                FROM public.user_library_tracks WHERE user_id = v_user_id AND track_id = v_track_id;
            END IF;

            v_payload := jsonb_build_object('track_id', v_track_id) ||
                         CASE WHEN v_op = 'upsert' THEN jsonb_build_object(
                             'added_at', v_ts,
                             'source', COALESCE(NULLIF(btrim(v_payload->>'source'), ''), 'library')
                         ) ELSE '{}'::jsonb END;

        ELSIF v_entity_type = 'user_item_favorite' THEN
            v_item_type := v_payload->>'item_type';
            v_item_id   := v_payload->>'item_id';
            IF v_item_type NOT IN ('artist', 'album', 'playlist', 'podcast')
               OR v_item_id IS NULL OR char_length(v_item_id) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            v_ts := COALESCE(public._v5_try_parse_timestamptz(COALESCE(v_payload->>'favorited_at', v_payload->>'created_at')), now());
            v_entity_key := v_item_type || ':' || v_item_id;

            INSERT INTO public.user_item_favorites (
                user_id, item_type, item_id, created_at, metadata, deleted, deleted_at, modified_hlc, modified_by, updated_at
            ) VALUES (
                v_user_id, v_item_type, v_item_id, v_ts,
                COALESCE(CASE WHEN jsonb_typeof(v_payload->'metadata') = 'object' THEN v_payload->'metadata' END, '{}'::jsonb),
                (v_op = 'delete'), CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                v_hlc, v_device_id, now()
            )
            ON CONFLICT (user_id, item_type, item_id) DO UPDATE SET
                created_at   = CASE WHEN v_op = 'upsert' THEN COALESCE(public._v5_try_parse_timestamptz(COALESCE(v_payload->>'favorited_at', v_payload->>'created_at')), user_item_favorites.created_at) ELSE user_item_favorites.created_at END,
                metadata     = CASE WHEN v_op = 'upsert' AND jsonb_typeof(v_payload->'metadata') = 'object' THEN v_payload->'metadata' ELSE user_item_favorites.metadata END,
                deleted      = (v_op = 'delete'),
                deleted_at   = CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                updated_at   = now()
            WHERE (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (user_item_favorites.modified_hlc, user_item_favorites.modified_by)
            RETURNING TRUE INTO v_applied;

            IF NOT COALESCE(v_applied, FALSE) THEN
                SELECT modified_hlc, modified_by INTO v_cur_hlc, v_cur_by
                FROM public.user_item_favorites WHERE user_id = v_user_id AND item_type = v_item_type AND item_id = v_item_id;
            END IF;

            v_payload := jsonb_build_object('item_type', v_item_type, 'item_id', v_item_id) ||
                         CASE WHEN v_op = 'upsert' THEN jsonb_build_object(
                             'favorited_at', v_ts,
                             'metadata', COALESCE(CASE WHEN jsonb_typeof(v_payload->'metadata') = 'object' THEN v_payload->'metadata' END, '{}'::jsonb)
                         ) ELSE '{}'::jsonb END;

        ELSIF v_entity_type = 'playlist' THEN
            IF (v_payload->>'id') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            v_playlist_id   := (v_payload->>'id')::UUID;
            v_playlist_name := btrim(COALESCE(v_payload->>'name', ''));
            IF v_op = 'upsert' AND char_length(v_playlist_name) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            IF v_op = 'delete' AND v_playlist_name = '' THEN
                v_playlist_name := 'Deleted Playlist';
            END IF;
            v_ts := COALESCE(public._v5_try_parse_timestamptz(v_payload->>'created_at'), now());
            IF v_payload ? 'is_public' AND v_payload->>'is_public' IS NOT NULL THEN
                v_bool := public._v5_try_parse_boolean(v_payload->>'is_public');
                IF v_bool IS NULL THEN
                    v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                    CONTINUE;
                END IF;
            ELSE
                v_bool := FALSE;
            END IF;
            v_entity_key := v_playlist_id::TEXT;

            INSERT INTO public.playlists (
                id, user_id, name, description, cover_url, is_public, created_at, deleted, deleted_at, modified_hlc, modified_by, updated_at
            ) VALUES (
                v_playlist_id, v_user_id, v_playlist_name,
                COALESCE(v_payload->>'description', ''),
                v_payload->>'cover_url',
                v_bool,
                v_ts, (v_op = 'delete'), CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                v_hlc, v_device_id, now()
            )
            ON CONFLICT (id) DO UPDATE SET
                name         = CASE WHEN v_op = 'upsert' THEN EXCLUDED.name ELSE playlists.name END,
                description  = CASE WHEN v_op = 'upsert' THEN EXCLUDED.description ELSE playlists.description END,
                cover_url    = CASE WHEN v_op = 'upsert' THEN EXCLUDED.cover_url ELSE playlists.cover_url END,
                is_public    = CASE WHEN v_op = 'upsert' THEN EXCLUDED.is_public ELSE playlists.is_public END,
                deleted      = (v_op = 'delete'),
                deleted_at   = CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                updated_at   = now()
            WHERE playlists.user_id = v_user_id
              AND (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (playlists.modified_hlc, playlists.modified_by)
            RETURNING TRUE INTO v_applied;

            IF NOT COALESCE(v_applied, FALSE) THEN
                SELECT modified_hlc, modified_by INTO v_cur_hlc, v_cur_by
                FROM public.playlists WHERE id = v_playlist_id AND user_id = v_user_id;
                IF NOT FOUND THEN
                    v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'PARENT_NOT_FOUND');
                    CONTINUE;
                END IF;
            END IF;

            v_payload := jsonb_build_object('id', v_playlist_id::TEXT) ||
                         CASE WHEN v_op = 'upsert' THEN jsonb_build_object(
                             'name', v_playlist_name,
                             'description', COALESCE(v_payload->>'description', ''),
                             'cover_url', v_payload->>'cover_url',
                             'is_public', v_bool
                         ) ELSE '{}'::jsonb END;

        ELSIF v_entity_type = 'playlist_track' THEN
            IF (v_payload->>'playlist_id') !~* '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
               OR COALESCE(char_length(v_payload->>'track_id'), 0) NOT BETWEEN 1 AND 256 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            v_playlist_id := (v_payload->>'playlist_id')::UUID;
            v_track_id    := v_payload->>'track_id';
            v_sort_key    := COALESCE(v_payload->>'sort_key', 'V');
            v_entity_key  := v_playlist_id::TEXT || ':' || v_track_id;

            IF v_op = 'upsert' AND (char_length(v_sort_key) NOT BETWEEN 1 AND 128 OR v_sort_key !~ '^[0-9A-Za-z]+$') THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;

            SELECT deleted INTO v_parent_deleted
            FROM public.playlists
            WHERE id = v_playlist_id AND user_id = v_user_id;

            IF NOT FOUND OR (v_op = 'upsert' AND v_parent_deleted) THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'PARENT_NOT_FOUND');
                CONTINUE;
            END IF;

            v_ts := COALESCE(public._v5_try_parse_timestamptz(v_payload->>'added_at'), now());

            IF v_op = 'upsert' THEN
                PERFORM public._v5_piggyback_track_meta(v_track_id, v_payload);
            END IF;

            INSERT INTO public.playlist_tracks (
                playlist_id, track_id, user_id, added_by, sort_key, added_at, deleted, deleted_at, modified_hlc, modified_by, updated_at
            ) VALUES (
                v_playlist_id, v_track_id, v_user_id, v_user_id, v_sort_key, v_ts,
                (v_op = 'delete'), CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                v_hlc, v_device_id, now()
            )
            ON CONFLICT (playlist_id, track_id) DO UPDATE SET
                sort_key     = CASE WHEN v_op = 'upsert' THEN EXCLUDED.sort_key ELSE playlist_tracks.sort_key END,
                added_at     = CASE WHEN v_op = 'upsert' THEN COALESCE(public._v5_try_parse_timestamptz(v_payload->>'added_at'), playlist_tracks.added_at) ELSE playlist_tracks.added_at END,
                deleted      = (v_op = 'delete'),
                deleted_at   = CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                updated_at   = now()
            WHERE (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (playlist_tracks.modified_hlc, playlist_tracks.modified_by)
            RETURNING TRUE INTO v_applied;

            IF NOT COALESCE(v_applied, FALSE) THEN
                SELECT modified_hlc, modified_by INTO v_cur_hlc, v_cur_by
                FROM public.playlist_tracks WHERE playlist_id = v_playlist_id AND track_id = v_track_id;
            END IF;

            v_payload := jsonb_build_object('playlist_id', v_playlist_id::TEXT, 'track_id', v_track_id) ||
                         CASE WHEN v_op = 'upsert' THEN jsonb_build_object('sort_key', v_sort_key, 'added_at', v_ts) ELSE '{}'::jsonb END;

        ELSIF v_entity_type = 'user_setting' THEN
            v_setting_key := v_payload->>'key';
            IF v_setting_key IS NULL OR char_length(v_setting_key) NOT BETWEEN 1 AND 128 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            v_entity_key := v_setting_key;

            INSERT INTO public.user_settings (user_id, settings, key_hlcs, modified_hlc, modified_by, updated_at)
            VALUES (v_user_id, '{}'::jsonb, '{}'::jsonb, 1, 'init', now())
            ON CONFLICT (user_id) DO NOTHING;

            SELECT key_hlcs -> v_setting_key INTO v_setting_meta
            FROM public.user_settings
            WHERE user_id = v_user_id
            FOR UPDATE;

            v_cur_hlc := COALESCE(public._v5_try_parse_bigint(v_setting_meta->>'hlc'), 0);
            v_cur_by  := COALESCE(v_setting_meta->>'by', '');

            IF (v_hlc, v_device_id) > (v_cur_hlc, v_cur_by) THEN
                UPDATE public.user_settings
                SET
                    settings = CASE
                        WHEN v_op = 'delete' THEN settings - v_setting_key
                        ELSE jsonb_set(settings, ARRAY[v_setting_key], COALESCE(v_payload->'value', 'null'::jsonb), true)
                    END,
                    key_hlcs = jsonb_set(
                        key_hlcs,
                        ARRAY[v_setting_key],
                        jsonb_build_object('hlc', v_hlc::TEXT, 'by', v_device_id, 'deleted', (v_op = 'delete')),
                        true
                    ),
                    modified_hlc = GREATEST(modified_hlc, v_hlc),
                    modified_by  = CASE WHEN (v_hlc, v_device_id) >= (modified_hlc, modified_by) THEN v_device_id ELSE modified_by END,
                    updated_at   = now()
                WHERE user_id = v_user_id;
                v_applied := TRUE;
            END IF;

            v_payload := jsonb_build_object('key', v_setting_key) ||
                         CASE WHEN v_op = 'upsert' THEN jsonb_build_object('value', v_payload->'value') ELSE '{}'::jsonb END;

        ELSIF v_entity_type = 'user_podcast_episode_state' THEN
            v_episode_id := v_payload->>'episode_id';
            v_podcast_id := v_payload->>'podcast_id';
            v_pos_ms     := COALESCE(public._v5_try_parse_bigint(v_payload->>'position_ms'), 0);
            v_dur_ms     := public._v5_try_parse_bigint(v_payload->>'duration_ms');
            IF v_episode_id IS NULL OR char_length(v_episode_id) NOT BETWEEN 1 AND 256
               OR (v_op = 'upsert' AND (v_podcast_id IS NULL OR char_length(v_podcast_id) NOT BETWEEN 1 AND 256))
               OR v_pos_ms < 0 THEN
                v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                CONTINUE;
            END IF;
            v_podcast_id := COALESCE(NULLIF(btrim(v_podcast_id), ''), 'unknown');
            v_ts := COALESCE(public._v5_try_parse_timestamptz(v_payload->>'played_at'), now());
            IF v_payload ? 'completed' AND v_payload->>'completed' IS NOT NULL THEN
                v_bool := public._v5_try_parse_boolean(v_payload->>'completed');
                IF v_bool IS NULL THEN
                    v_results := v_results || jsonb_build_object('mutation_id', v_mut_id::TEXT, 'status', 'rejected', 'error_code', 'INVALID_PAYLOAD');
                    CONTINUE;
                END IF;
            ELSE
                v_bool := FALSE;
            END IF;
            v_entity_key := v_episode_id;

            INSERT INTO public.user_podcast_episode_state (
                user_id, episode_id, podcast_id, position_sec, position_ms, duration_ms,
                completed, played_at, deleted, deleted_at, modified_hlc, modified_by, updated_at
            ) VALUES (
                v_user_id, v_episode_id, v_podcast_id,
                LEAST(2147483647, (v_pos_ms / 1000))::INT, v_pos_ms, v_dur_ms,
                v_bool, v_ts,
                (v_op = 'delete'), CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                v_hlc, v_device_id, now()
            )
            ON CONFLICT (user_id, episode_id) DO UPDATE SET
                podcast_id   = CASE WHEN v_op = 'upsert' THEN EXCLUDED.podcast_id ELSE user_podcast_episode_state.podcast_id END,
                position_sec = CASE WHEN v_op = 'upsert' THEN EXCLUDED.position_sec ELSE user_podcast_episode_state.position_sec END,
                position_ms  = CASE WHEN v_op = 'upsert' THEN EXCLUDED.position_ms ELSE user_podcast_episode_state.position_ms END,
                duration_ms  = CASE WHEN v_op = 'upsert' THEN COALESCE(EXCLUDED.duration_ms, user_podcast_episode_state.duration_ms) ELSE user_podcast_episode_state.duration_ms END,
                completed    = CASE WHEN v_op = 'upsert' THEN EXCLUDED.completed ELSE user_podcast_episode_state.completed END,
                played_at    = CASE WHEN v_op = 'upsert' THEN EXCLUDED.played_at ELSE user_podcast_episode_state.played_at END,
                deleted      = (v_op = 'delete'),
                deleted_at   = CASE WHEN v_op = 'delete' THEN now() ELSE NULL END,
                modified_hlc = EXCLUDED.modified_hlc,
                modified_by  = EXCLUDED.modified_by,
                updated_at   = now()
            WHERE (EXCLUDED.modified_hlc, EXCLUDED.modified_by) > (user_podcast_episode_state.modified_hlc, user_podcast_episode_state.modified_by)
            RETURNING TRUE INTO v_applied;

            IF NOT COALESCE(v_applied, FALSE) THEN
                SELECT modified_hlc, modified_by INTO v_cur_hlc, v_cur_by
                FROM public.user_podcast_episode_state WHERE user_id = v_user_id AND episode_id = v_episode_id;
            END IF;

            v_payload := jsonb_build_object('episode_id', v_episode_id) ||
                         CASE WHEN v_op = 'upsert' THEN jsonb_build_object(
                             'podcast_id', v_podcast_id,
                             'position_ms', v_pos_ms,
                             'duration_ms', v_dur_ms,
                             'completed', v_bool,
                             'played_at', v_ts
                         ) ELSE '{}'::jsonb END;
        END IF;

        IF COALESCE(v_applied, FALSE) THEN
            v_head_rev := v_head_rev + 1;
            v_own_rev  := v_head_rev;

            INSERT INTO public.sync_changelog_v5 (
                user_id, rev, mutation_id, entity_type, entity_key, op, occurred_hlc, origin_device_id, payload
            ) VALUES (
                v_user_id, v_head_rev, v_mut_id, v_entity_type, v_entity_key, v_op, v_hlc, v_device_id, v_payload
            );

            INSERT INTO public.sync_mutations_applied (
                user_id, mutation_id, entity_type, entity_key, status, assigned_rev
            ) VALUES (
                v_user_id, v_mut_id, v_entity_type, v_entity_key, 'applied', v_head_rev
            );

            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'applied',
                'rev', v_head_rev::TEXT
            );
        ELSE
            INSERT INTO public.sync_mutations_applied (
                user_id, mutation_id, entity_type, entity_key, status, assigned_rev
            ) VALUES (
                v_user_id, v_mut_id, v_entity_type, v_entity_key, 'stale', NULL
            );

            v_results := v_results || jsonb_build_object(
                'mutation_id', v_mut_id::TEXT,
                'status', 'stale',
                'server_hlc', COALESCE(v_cur_hlc::TEXT, '0'),
                'server_by', COALESCE(v_cur_by, '')
            );
        END IF;
    END LOOP;

    UPDATE public.user_sync_state
    SET head_rev = v_head_rev, updated_at = now()
    WHERE user_id = v_user_id;

    PERFORM public._plane_c_touch_activity(v_user_id, v_device_id);

    RETURN jsonb_build_object(
        'protocol_version', 5,
        'status', 'OK',
        'server_time_ms', v_server_now_ms::TEXT,
        'own_rev', CASE WHEN v_own_rev IS NOT NULL THEN v_own_rev::TEXT ELSE NULL END,
        'head_rev', v_head_rev::TEXT,
        'results', v_results
    );
END;
$$;

-- 5. Authenticated RPC for clients to contribute locally resolved track metadata (meta_tier = 1).
CREATE OR REPLACE FUNCTION public.sync_contribute_catalog_v5(p_tracks JSONB)
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_user_id    UUID := auth.uid();
    v_item       JSONB;
    v_dur        BIGINT;
    v_accepted   INT := 0;
    v_ignored    INT := 0;
    v_window_hr  TIMESTAMPTZ := date_trunc('hour', clock_timestamp());
    v_calls      INT := 0;
BEGIN
    IF v_user_id IS NULL THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'UNAUTHORIZED');
    END IF;

    IF p_tracks IS NULL OR jsonb_typeof(p_tracks) <> 'array' OR jsonb_array_length(p_tracks) > 50 THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'INVALID_BATCH', 'max_batch_size', 50);
    END IF;

    INSERT INTO public.track_hint_rate_limits (user_id, window_hour, call_count)
    VALUES (v_user_id, v_window_hr, 1)
    ON CONFLICT (user_id, window_hour) DO UPDATE SET
        call_count = track_hint_rate_limits.call_count + 1
    RETURNING call_count INTO v_calls;

    IF v_calls > 60 THEN
        RETURN jsonb_build_object('protocol_version', 5, 'status', 'RATE_LIMITED', 'rate_limited', TRUE);
    END IF;

    FOR v_item IN SELECT value FROM jsonb_array_elements(p_tracks) LOOP
        v_dur := public._v5_try_parse_bigint(COALESCE(v_item->>'duration_sec', v_item->>'duration_seconds'));
        IF public.upsert_track_index_v5(
            p_track_id     => COALESCE(v_item->>'track_id', v_item->>'id'),
            p_title        => v_item->>'title',
            p_artist       => COALESCE(v_item->>'artist_name', v_item->>'artist'),
            p_album        => COALESCE(v_item->>'album_name', v_item->>'album'),
            p_thumb_url    => COALESCE(v_item->>'thumb_url', v_item->>'cover_url'),
            p_duration_sec => CASE WHEN v_dur BETWEEN 1 AND 86400 THEN v_dur::INT ELSE NULL END,
            p_tier         => 1::SMALLINT
        ) THEN
            v_accepted := v_accepted + 1;
        ELSE
            v_ignored := v_ignored + 1;
        END IF;
    END LOOP;

    RETURN jsonb_build_object(
        'protocol_version', 5,
        'status', 'OK',
        'accepted', v_accepted,
        'ignored', v_ignored
    );
END;
$$;

REVOKE ALL ON FUNCTION public.sync_contribute_catalog_v5(JSONB) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION public.sync_contribute_catalog_v5(JSONB) TO authenticated, service_role;
