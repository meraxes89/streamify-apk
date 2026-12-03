-- Wrapped Telemetry Phase 2: Extend public.track_index with nullable release/genre/mood/audio
-- enrichment columns so Plane D workers can populate meta_tier = 3 without breaking existing RPCs.

BEGIN;

ALTER TABLE public.track_index
    ADD COLUMN IF NOT EXISTS release_year SMALLINT,
    ADD COLUMN IF NOT EXISTS genres TEXT[] NOT NULL DEFAULT '{}'::TEXT[],
    ADD COLUMN IF NOT EXISTS moods TEXT[] NOT NULL DEFAULT '{}'::TEXT[],
    ADD COLUMN IF NOT EXISTS language_tag TEXT,
    ADD COLUMN IF NOT EXISTS bpm REAL,
    ADD COLUMN IF NOT EXISTS loudness_db REAL,
    ADD COLUMN IF NOT EXISTS popularity_log_tier SMALLINT,
    ADD COLUMN IF NOT EXISTS content_type TEXT NOT NULL DEFAULT 'MUSIC',
    ADD COLUMN IF NOT EXISTS meta_tier SMALLINT NOT NULL DEFAULT 1;

CREATE INDEX IF NOT EXISTS idx_track_index_release_year
    ON public.track_index (release_year)
    WHERE release_year IS NOT NULL;

COMMIT;
