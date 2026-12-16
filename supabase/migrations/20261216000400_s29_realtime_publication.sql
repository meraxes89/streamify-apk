-- Phase 2 (S11/S22/S29): Enable Supabase Realtime publication ONLY on the two O(1)
-- user_id-keyed signal tables (user_sync_state and user_playback_handoff).
-- Keeps WAL amplification & per-subscriber RLS evaluation minimal.

BEGIN;

ALTER TABLE public.user_sync_state REPLICA IDENTITY DEFAULT;
ALTER TABLE public.user_playback_handoff REPLICA IDENTITY DEFAULT;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime'
              AND schemaname = 'public'
              AND tablename = 'user_sync_state'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.user_sync_state;
        END IF;

        IF NOT EXISTS (
            SELECT 1 FROM pg_publication_tables
            WHERE pubname = 'supabase_realtime'
              AND schemaname = 'public'
              AND tablename = 'user_playback_handoff'
        ) THEN
            ALTER PUBLICATION supabase_realtime ADD TABLE public.user_playback_handoff;
        END IF;
    END IF;
END;
$$;

COMMIT;
