-- Phase 1: Quarantine & Heal Live Supabase Track Metadata (#466 / Sync v5 Catalog)
-- Enforces:
--   1. Canonical storage (track_index) never holds sentinel placeholder strings.
--   2. Monotonic meta_tier (0 = stub/NULL, 1 = client-contributed, 2 = verified/enriched).
--   3. Salvages valid user_likes.snapshot metadata into track_index (tier 1).
--   4. Prevents future DB poisoning via clean_meta_text + BEFORE INSERT OR UPDATE trigger.

-- 1. Allow NULL title in canonical storage so unknown metadata is NULL, never "Unknown Track".
ALTER TABLE public.track_index
    ALTER COLUMN title DROP NOT NULL;

ALTER TABLE public.track_index
    ADD COLUMN IF NOT EXISTS meta_tier SMALLINT NOT NULL DEFAULT 0;

-- 2. Helper to strip sentinel placeholders and empty strings to NULL.
CREATE OR REPLACE FUNCTION public.clean_meta_text(p_val TEXT)
RETURNS TEXT
LANGUAGE sql
IMMUTABLE
AS $$
    SELECT CASE
        WHEN public._plane_d_is_placeholder(p_val) THEN NULL
        ELSE btrim(p_val)
    END;
$$;

-- 3. Scrub existing sentinel strings from track_index and align meta_tier.
UPDATE public.track_index
SET
    title              = public.clean_meta_text(title),
    artist_name        = public.clean_meta_text(artist_name),
    album_name         = NULLIF(btrim(album_name), ''),
    thumb_url          = NULLIF(btrim(thumb_url), ''),
    meta_tier          = CASE
        WHEN metadata_authority >= 50 AND public.clean_meta_text(title) IS NOT NULL THEN 2
        WHEN public.clean_meta_text(title) IS NOT NULL THEN GREATEST(meta_tier, 1)
        ELSE 0
    END,
    metadata_authority = CASE
        WHEN public.clean_meta_text(title) IS NULL THEN 0
        ELSE metadata_authority
    END,
    updated_at         = now()
WHERE public._plane_d_is_placeholder(title)
   OR public._plane_d_is_placeholder(artist_name)
   OR (meta_tier = 0 AND public.clean_meta_text(title) IS NOT NULL);

-- 4. Salvage valid user_likes.snapshot metadata into track_index at meta_tier = 1.
WITH salvaged AS (
    SELECT DISTINCT ON (n.canonical_id)
        n.canonical_id,
        n.source,
        n.external_id,
        public.clean_meta_text(ul.snapshot->>'title') AS title,
        public.clean_meta_text(ul.snapshot->>'artist') AS artist_name,
        public.clean_meta_text(ul.snapshot->>'album') AS album_name,
        NULLIF(btrim(COALESCE(ul.snapshot->>'cover_url', ul.snapshot->>'thumbnail')), '') AS thumb_url,
        CASE
            WHEN public._v5_try_parse_bigint(COALESCE(ul.snapshot->>'duration_sec', ul.snapshot->>'duration_seconds')) BETWEEN 1 AND 86400
                THEN public._v5_try_parse_bigint(COALESCE(ul.snapshot->>'duration_sec', ul.snapshot->>'duration_seconds'))::INT
            ELSE NULL
        END AS duration_sec
    FROM public.user_likes ul
    CROSS JOIN LATERAL public._plane_d_normalize_track_id(ul.track_id) n
    WHERE ul.snapshot IS NOT NULL
      AND public.clean_meta_text(ul.snapshot->>'title') IS NOT NULL
    ORDER BY n.canonical_id, ul.modified_hlc DESC
)
INSERT INTO public.track_index (
    id, source, external_id, title, artist_name, album_name,
    duration_sec, thumb_url, metadata_authority, meta_tier,
    enrichment_status, catalog_version, updated_at
)
SELECT
    s.canonical_id,
    s.source,
    s.external_id,
    left(s.title, 512),
    left(s.artist_name, 512),
    left(s.album_name, 512),
    s.duration_sec,
    left(s.thumb_url, 1024),
    10,
    1,
    'pending',
    1,
    now()
FROM salvaged s
ON CONFLICT (id) DO UPDATE SET
    title              = COALESCE(public.clean_meta_text(track_index.title), EXCLUDED.title),
    artist_name        = COALESCE(public.clean_meta_text(track_index.artist_name), EXCLUDED.artist_name),
    album_name         = COALESCE(NULLIF(btrim(track_index.album_name), ''), EXCLUDED.album_name),
    thumb_url          = COALESCE(NULLIF(btrim(track_index.thumb_url), ''), EXCLUDED.thumb_url),
    duration_sec       = CASE
        WHEN COALESCE(track_index.duration_sec, 0) <= 0 THEN EXCLUDED.duration_sec
        ELSE track_index.duration_sec
    END,
    meta_tier          = GREATEST(track_index.meta_tier, EXCLUDED.meta_tier),
    metadata_authority = GREATEST(track_index.metadata_authority, EXCLUDED.metadata_authority),
    catalog_version    = track_index.catalog_version + 1,
    updated_at         = now()
WHERE track_index.meta_tier < EXCLUDED.meta_tier
   OR public.clean_meta_text(track_index.title) IS NULL;

-- 5. Mark queue entries satisfied where track_index is already tier 2 (verified/enriched).
UPDATE public.catalog_enrichment_queue q
SET
    status     = 'done',
    updated_at = now()
FROM public.track_index ti
WHERE q.track_id = ti.id
  AND q.status = 'queued'
  AND ti.meta_tier >= 2;

-- 6. Monotonic upsert helper for track_index (used by RPCs & backfill).
CREATE OR REPLACE FUNCTION public.upsert_track_index_v5(
    p_track_id     TEXT,
    p_title        TEXT,
    p_artist       TEXT DEFAULT NULL,
    p_album        TEXT DEFAULT NULL,
    p_thumb_url    TEXT DEFAULT NULL,
    p_duration_sec INT  DEFAULT NULL,
    p_tier         SMALLINT DEFAULT 1
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $$
DECLARE
    v_norm   RECORD;
    v_title  TEXT := left(public.clean_meta_text(p_title), 512);
    v_artist TEXT := left(public.clean_meta_text(p_artist), 512);
    v_album  TEXT := left(public.clean_meta_text(p_album), 512);
    v_thumb  TEXT := CASE
        WHEN p_thumb_url ~ '^https://' THEN left(btrim(p_thumb_url), 1024)
        WHEN p_thumb_url ~ '^http://'  THEN 'https://' || substring(left(btrim(p_thumb_url), 1024) FROM 8)
        ELSE NULL
    END;
    v_dur    INT  := CASE WHEN p_duration_sec BETWEEN 1 AND 86400 THEN p_duration_sec ELSE NULL END;
    v_tier   SMALLINT := LEAST(GREATEST(COALESCE(p_tier, 1), 0), 2);
    v_auth   SMALLINT := CASE WHEN v_tier >= 2 THEN 100 WHEN v_tier = 1 THEN 10 ELSE 0 END;
    v_status TEXT     := CASE WHEN v_tier >= 2 THEN 'enriched' ELSE 'pending' END;
BEGIN
    SELECT * INTO v_norm FROM public._plane_d_normalize_track_id(p_track_id);
    IF NOT FOUND OR v_title IS NULL THEN
        RETURN FALSE;
    END IF;

    INSERT INTO public.track_index (
        id, source, external_id, title, artist_name, album_name,
        duration_sec, thumb_url, metadata_authority, meta_tier,
        enrichment_status, catalog_version, updated_at
    ) VALUES (
        v_norm.canonical_id, v_norm.source, v_norm.external_id,
        v_title, v_artist, v_album, v_dur, v_thumb,
        v_auth, v_tier, v_status, 1, now()
    )
    ON CONFLICT (id) DO UPDATE SET
        title = CASE
            WHEN EXCLUDED.meta_tier > track_index.meta_tier AND EXCLUDED.title IS NOT NULL THEN EXCLUDED.title
            ELSE COALESCE(public.clean_meta_text(track_index.title), EXCLUDED.title)
        END,
        artist_name = CASE
            WHEN EXCLUDED.meta_tier > track_index.meta_tier AND EXCLUDED.artist_name IS NOT NULL THEN EXCLUDED.artist_name
            ELSE COALESCE(public.clean_meta_text(track_index.artist_name), EXCLUDED.artist_name)
        END,
        album_name = CASE
            WHEN EXCLUDED.meta_tier > track_index.meta_tier AND EXCLUDED.album_name IS NOT NULL THEN EXCLUDED.album_name
            ELSE COALESCE(NULLIF(btrim(track_index.album_name), ''), EXCLUDED.album_name)
        END,
        thumb_url = CASE
            WHEN EXCLUDED.meta_tier > track_index.meta_tier AND EXCLUDED.thumb_url IS NOT NULL THEN EXCLUDED.thumb_url
            ELSE COALESCE(NULLIF(btrim(track_index.thumb_url), ''), EXCLUDED.thumb_url)
        END,
        duration_sec = CASE
            WHEN EXCLUDED.meta_tier > track_index.meta_tier AND EXCLUDED.duration_sec IS NOT NULL THEN EXCLUDED.duration_sec
            WHEN COALESCE(track_index.duration_sec, 0) <= 0 THEN EXCLUDED.duration_sec
            ELSE track_index.duration_sec
        END,
        meta_tier          = GREATEST(track_index.meta_tier, EXCLUDED.meta_tier),
        metadata_authority = GREATEST(track_index.metadata_authority, EXCLUDED.metadata_authority),
        enrichment_status  = CASE WHEN EXCLUDED.meta_tier >= 2 THEN 'enriched' ELSE track_index.enrichment_status END,
        catalog_version    = track_index.catalog_version + 1,
        updated_at         = now()
    WHERE track_index.meta_tier <= EXCLUDED.meta_tier
       OR public.clean_meta_text(track_index.title) IS NULL
       OR (track_index.thumb_url IS NULL AND EXCLUDED.thumb_url IS NOT NULL)
       OR (COALESCE(track_index.duration_sec, 0) <= 0 AND EXCLUDED.duration_sec IS NOT NULL);

    RETURN TRUE;
END;
$$;

-- 7. Trigger guard on track_index: never allow sentinel strings or metadata downgrades.
CREATE OR REPLACE FUNCTION public.tg_track_index_guard()
RETURNS TRIGGER
LANGUAGE plpgsql
AS $$
BEGIN
    NEW.title       := public.clean_meta_text(NEW.title);
    NEW.artist_name := public.clean_meta_text(NEW.artist_name);
    NEW.album_name  := NULLIF(btrim(NEW.album_name), '');
    NEW.thumb_url   := NULLIF(btrim(NEW.thumb_url), '');

    IF NEW.title IS NULL THEN
        NEW.meta_tier := 0;
        NEW.metadata_authority := 0;
    ELSIF NEW.meta_tier = 0 THEN
        NEW.meta_tier := CASE WHEN NEW.metadata_authority >= 50 THEN 2 ELSE 1 END;
    END IF;

    IF TG_OP = 'UPDATE' AND OLD.title IS NOT NULL THEN
        IF NEW.meta_tier < OLD.meta_tier OR NEW.title IS NULL THEN
            NEW.title       := OLD.title;
            NEW.artist_name := COALESCE(OLD.artist_name, NEW.artist_name);
            NEW.album_name  := COALESCE(OLD.album_name, NEW.album_name);
            NEW.thumb_url   := COALESCE(OLD.thumb_url, NEW.thumb_url);
            NEW.duration_sec := COALESCE(OLD.duration_sec, NEW.duration_sec);
            NEW.meta_tier   := OLD.meta_tier;
            NEW.metadata_authority := GREATEST(OLD.metadata_authority, NEW.metadata_authority);
        END IF;
    END IF;

    RETURN NEW;
END;
$$;

DROP TRIGGER IF EXISTS trg_track_index_clean_and_monotonic ON public.track_index;
CREATE TRIGGER trg_track_index_clean_and_monotonic
    BEFORE INSERT OR UPDATE ON public.track_index
    FOR EACH ROW
    EXECUTE FUNCTION public.tg_track_index_guard();

-- 8. Stop ingest_track_hints from inserting 'Unknown Track' / 'Unknown Artist' sentinels.
CREATE OR REPLACE FUNCTION public.ingest_track_hints(p_hints jsonb)
 RETURNS jsonb
 LANGUAGE plpgsql
 SECURITY DEFINER
 SET search_path TO 'public', 'pg_temp'
AS $function$
DECLARE
    v_user_id     UUID := auth.uid();
    v_item        JSONB;
    v_norm        RECORD;
    v_title       TEXT;
    v_artist      TEXT;
    v_album       TEXT;
    v_dur_big     BIGINT;
    v_dur         INT;
    v_thumb       TEXT;
    v_existing    RECORD;
    v_accepted    INT := 0;
    v_ignored     INT := 0;
    v_enqueued    INT := 0;
    v_quality     SMALLINT;
    v_need_enrich BOOLEAN;
    v_window_hr   TIMESTAMPTZ := date_trunc('hour', clock_timestamp());
    v_hint_calls  INT := 0;
BEGIN
    IF v_user_id IS NULL THEN
        RETURN jsonb_build_object('status', 'UNAUTHORIZED');
    END IF;

    IF p_hints IS NULL OR jsonb_typeof(p_hints) <> 'array' OR jsonb_array_length(p_hints) > 100 THEN
        RETURN jsonb_build_object('status', 'INVALID_BATCH', 'max_batch_size', 100);
    END IF;

    INSERT INTO public.track_hint_rate_limits (user_id, window_hour, call_count)
    VALUES (v_user_id, v_window_hr, 1)
    ON CONFLICT (user_id, window_hour) DO UPDATE SET
        call_count = track_hint_rate_limits.call_count + 1
    RETURNING call_count INTO v_hint_calls;

    IF v_hint_calls > 60 THEN
        RETURN jsonb_build_object('status', 'RATE_LIMITED', 'rate_limited', true);
    END IF;

    FOR v_item IN SELECT value FROM jsonb_array_elements(p_hints) LOOP
        SELECT * INTO v_norm FROM public._plane_d_normalize_track_id(v_item->>'track_id');
        IF NOT FOUND THEN
            CONTINUE;
        END IF;

        v_title   := public.clean_meta_text(v_item->>'title');
        v_artist  := public.clean_meta_text(v_item->>'artist_name');
        v_album   := public.clean_meta_text(v_item->>'album_name');
        v_dur_big := public._v5_try_parse_bigint(v_item->>'duration_sec');
        v_dur     := CASE
            WHEN v_dur_big IS NOT NULL AND v_dur_big BETWEEN 1 AND 86400 THEN v_dur_big::INT
            ELSE NULL
        END;
        v_thumb   := CASE
            WHEN (v_item->>'thumb_url') ~ '^https://' THEN left(btrim(v_item->>'thumb_url'), 1024)
            WHEN (v_item->>'thumb_url') ~ '^http://'  THEN 'https://' || substring(left(btrim(v_item->>'thumb_url'), 1024) FROM 8)
            ELSE NULL
        END;

        SELECT id, title, artist_name, album_name, duration_sec, thumb_url, metadata_authority, meta_tier, enrichment_status
        INTO v_existing
        FROM public.track_index
        WHERE id = v_norm.canonical_id;

        IF FOUND AND v_existing.metadata_authority >= 50 THEN
            v_ignored := v_ignored + 1;
            CONTINUE;
        END IF;

        IF NOT FOUND THEN
            v_quality := (CASE WHEN v_dur IS NOT NULL THEN 35 ELSE 0 END)
                       + (CASE WHEN v_title IS NOT NULL THEN 20 ELSE 0 END)
                       + (CASE WHEN v_artist IS NOT NULL THEN 20 ELSE 0 END)
                       + (CASE WHEN v_thumb IS NOT NULL THEN 15 ELSE 0 END)
                       + (CASE WHEN v_album IS NOT NULL THEN 10 ELSE 0 END);

            INSERT INTO public.track_index (
                id, source, external_id, title, artist_name, album_name,
                duration_sec, thumb_url, metadata_authority, meta_tier,
                metadata_quality, enrichment_status, catalog_version
            ) VALUES (
                v_norm.canonical_id, v_norm.source, v_norm.external_id,
                left(v_title, 512),
                left(v_artist, 512),
                left(v_album, 512),
                v_dur,
                v_thumb,
                CASE WHEN v_title IS NOT NULL AND v_artist IS NOT NULL THEN 10 ELSE 0 END,
                CASE WHEN v_title IS NOT NULL THEN 1 ELSE 0 END,
                v_quality,
                'pending',
                1
            )
            ON CONFLICT (id) DO NOTHING;

            v_accepted    := v_accepted + 1;
            v_need_enrich := TRUE;
        ELSE
            UPDATE public.track_index
            SET
                title              = CASE WHEN public.clean_meta_text(title) IS NULL AND v_title IS NOT NULL THEN left(v_title, 512) ELSE title END,
                artist_name        = CASE WHEN public.clean_meta_text(artist_name) IS NULL AND v_artist IS NOT NULL THEN left(v_artist, 512) ELSE artist_name END,
                album_name         = COALESCE(NULLIF(btrim(album_name), ''), left(v_album, 512)),
                duration_sec       = CASE WHEN COALESCE(duration_sec, 0) = 0 AND v_dur IS NOT NULL THEN v_dur ELSE duration_sec END,
                thumb_url          = COALESCE(thumb_url, v_thumb),
                metadata_authority = GREATEST(metadata_authority, CASE WHEN v_title IS NOT NULL THEN 10 ELSE 0 END),
                meta_tier          = GREATEST(meta_tier, CASE WHEN v_title IS NOT NULL THEN 1 ELSE 0 END),
                catalog_version    = catalog_version + 1,
                updated_at         = now()
            WHERE id = v_norm.canonical_id
              AND metadata_authority < 50
              AND (
                  (public.clean_meta_text(title) IS NULL AND v_title IS NOT NULL)
                  OR (public.clean_meta_text(artist_name) IS NULL AND v_artist IS NOT NULL)
                  OR (COALESCE(duration_sec, 0) = 0 AND v_dur IS NOT NULL)
                  OR (thumb_url IS NULL AND v_thumb IS NOT NULL)
                  OR (album_name IS NULL AND v_album IS NOT NULL)
              );

            IF FOUND THEN
                v_accepted := v_accepted + 1;
            ELSE
                v_ignored := v_ignored + 1;
            END IF;

            v_need_enrich := (v_existing.enrichment_status <> 'enriched');
        END IF;

        IF v_need_enrich THEN
            INSERT INTO public.catalog_enrichment_queue (track_id, source, external_id, priority, reason)
            VALUES (
                v_norm.canonical_id,
                v_norm.source,
                v_norm.external_id,
                CASE WHEN COALESCE(v_dur, v_existing.duration_sec, 0) = 0 THEN 100 ELSE 50 END,
                CASE WHEN COALESCE(v_dur, v_existing.duration_sec, 0) = 0 THEN 'missing_duration' ELSE 'verify_hint' END
            )
            ON CONFLICT (track_id) DO UPDATE SET
                priority   = GREATEST(catalog_enrichment_queue.priority, EXCLUDED.priority),
                updated_at = now()
            WHERE catalog_enrichment_queue.status = 'queued';

            v_enqueued := v_enqueued + 1;
        END IF;
    END LOOP;

    RETURN jsonb_build_object(
        'status', 'OK',
        'accepted', v_accepted,
        'ignored_higher_authority', v_ignored,
        'enqueued_for_enrichment', v_enqueued,
        'rate_limited', false
    );
END;
$function$;
