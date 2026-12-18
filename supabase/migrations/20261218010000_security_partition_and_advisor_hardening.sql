-- Security, Partition, and Advisor Hardening (2026-12-18)
-- Fixes:
--   1. Move Dec-2026 rows out of sync_changelog_v5_default & sync_mutations_applied_default
--      into y2026m12 partitions so cron job 13 (sync_v5_partition_retention) succeeds.
--   2. Enable & force RLS and revoke anon/authenticated default grants on all child
--      partitions of sync_changelog_v5 and sync_mutations_applied, and update
--      maintain_sync_v5_partitions() so future monthly partitions inherit the lockdown.
--   3. Set security_invoker = true on public.tracks; revoke anon EXECUTE on 7
--      SECURITY DEFINER functions; pin search_path on private._compute_blend_member_hash
--      and private._plane_g_base62_4; move vector extension to extensions schema.
--   4. Fix 6 auth_rls_initplan policies on vault/quota tables and add 10 covering FK indexes.
--   5. Unschedule duplicate pg_cron jobs.

-- ============================================================================
-- 1. Backfill missing y2026m12 partitions & move Dec-2026 rows out of _default
-- ============================================================================
DO $$
DECLARE
    v_count BIGINT;
BEGIN
    IF to_regclass('public.sync_changelog_v5_y2026m12') IS NULL THEN
        CREATE TEMP TABLE _tmp_changelog_202612 ON COMMIT DROP AS
        SELECT * FROM public.sync_changelog_v5_default
        WHERE created_at >= '2026-12-01 00:00:00+00'::TIMESTAMPTZ
          AND created_at <  '2027-01-01 00:00:00+00'::TIMESTAMPTZ;

        GET DIAGNOSTICS v_count = ROW_COUNT;
        IF v_count > 0 THEN
            DELETE FROM public.sync_changelog_v5_default
            WHERE created_at >= '2026-12-01 00:00:00+00'::TIMESTAMPTZ
              AND created_at <  '2027-01-01 00:00:00+00'::TIMESTAMPTZ;
        END IF;

        CREATE TABLE public.sync_changelog_v5_y2026m12
            PARTITION OF public.sync_changelog_v5
            FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');

        IF v_count > 0 THEN
            INSERT INTO public.sync_changelog_v5
            SELECT * FROM _tmp_changelog_202612;
        END IF;
    END IF;

    IF to_regclass('public.sync_mutations_applied_y2026m12') IS NULL THEN
        CREATE TEMP TABLE _tmp_mutations_202612 ON COMMIT DROP AS
        SELECT * FROM public.sync_mutations_applied_default
        WHERE applied_at >= '2026-12-01 00:00:00+00'::TIMESTAMPTZ
          AND applied_at <  '2027-01-01 00:00:00+00'::TIMESTAMPTZ;

        GET DIAGNOSTICS v_count = ROW_COUNT;
        IF v_count > 0 THEN
            DELETE FROM public.sync_mutations_applied_default
            WHERE applied_at >= '2026-12-01 00:00:00+00'::TIMESTAMPTZ
              AND applied_at <  '2027-01-01 00:00:00+00'::TIMESTAMPTZ;
        END IF;

        CREATE TABLE public.sync_mutations_applied_y2026m12
            PARTITION OF public.sync_mutations_applied
            FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');

        IF v_count > 0 THEN
            INSERT INTO public.sync_mutations_applied
            SELECT * FROM _tmp_mutations_202612;
        END IF;
    END IF;
END $$;

-- ============================================================================
-- 2. Lock down all existing child partitions & future partitions in maintenance
-- ============================================================================
DO $$
DECLARE
    v_part RECORD;
BEGIN
    FOR v_part IN
        SELECT p.relname AS parent_name, c.relname AS child_name
        FROM pg_inherits inh
        JOIN pg_class c ON c.oid = inh.inhrelid
        JOIN pg_class p ON p.oid = inh.inhparent
        JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = 'public'
          AND p.relname IN ('sync_changelog_v5', 'sync_mutations_applied')
    LOOP
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', v_part.child_name);
        EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', v_part.child_name);
        EXECUTE format('REVOKE ALL ON public.%I FROM PUBLIC, anon, authenticated', v_part.child_name);

        IF v_part.parent_name = 'sync_changelog_v5' THEN
            EXECUTE format('GRANT SELECT ON public.%I TO authenticated', v_part.child_name);
            EXECUTE format('DROP POLICY IF EXISTS sync_changelog_v5_select_own ON public.%I', v_part.child_name);
            EXECUTE format(
                'CREATE POLICY sync_changelog_v5_select_own ON public.%I FOR SELECT TO authenticated USING ((SELECT auth.uid()) = user_id)',
                v_part.child_name
            );
        END IF;
    END LOOP;
END $$;

CREATE OR REPLACE FUNCTION public.maintain_sync_v5_partitions(p_retention INTERVAL DEFAULT INTERVAL '60 days')
RETURNS JSONB
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_month DATE;
    v_end DATE;
    v_suffix TEXT;
    v_cl_name TEXT;
    v_ma_name TEXT;
    v_cutoff TIMESTAMPTZ := date_trunc('month', now() - p_retention);
    v_part RECORD;
    v_dropped INT := 0;
BEGIN
    FOR i IN 0..3 LOOP
        v_month := (date_trunc('month', now()) + (i || ' months')::INTERVAL)::DATE;
        v_end := (v_month + INTERVAL '1 month')::DATE;
        v_suffix := to_char(v_month, '"y"YYYY"m"MM');
        v_cl_name := 'sync_changelog_v5_' || v_suffix;
        v_ma_name := 'sync_mutations_applied_' || v_suffix;

        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS public.%I PARTITION OF public.sync_changelog_v5 FOR VALUES FROM (%L) TO (%L)',
            v_cl_name, v_month::TIMESTAMPTZ, v_end::TIMESTAMPTZ
        );
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', v_cl_name);
        EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', v_cl_name);
        EXECUTE format('REVOKE ALL ON public.%I FROM PUBLIC, anon, authenticated', v_cl_name);
        EXECUTE format('GRANT SELECT ON public.%I TO authenticated', v_cl_name);
        EXECUTE format('DROP POLICY IF EXISTS sync_changelog_v5_select_own ON public.%I', v_cl_name);
        EXECUTE format(
            'CREATE POLICY sync_changelog_v5_select_own ON public.%I FOR SELECT TO authenticated USING ((SELECT auth.uid()) = user_id)',
            v_cl_name
        );

        EXECUTE format(
            'CREATE TABLE IF NOT EXISTS public.%I PARTITION OF public.sync_mutations_applied FOR VALUES FROM (%L) TO (%L)',
            v_ma_name, v_month::TIMESTAMPTZ, v_end::TIMESTAMPTZ
        );
        EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', v_ma_name);
        EXECUTE format('ALTER TABLE public.%I FORCE ROW LEVEL SECURITY', v_ma_name);
        EXECUTE format('REVOKE ALL ON public.%I FROM PUBLIC, anon, authenticated', v_ma_name);
    END LOOP;

    FOR v_part IN
        SELECT c.relname AS part_name,
               pg_get_expr(c.relpartbound, c.oid) AS bound_expr
        FROM pg_inherits inh
        JOIN pg_class c ON c.oid = inh.inhrelid
        JOIN pg_class p ON p.oid = inh.inhparent
        WHERE p.relname = 'sync_changelog_v5'
          AND c.relname ~ '^sync_changelog_v5_y[0-9]{4}m[0-9]{2}$'
    LOOP
        v_month := to_date(substring(v_part.part_name FROM 'y([0-9]{4}m[0-9]{2})$'), 'YYYY"m"MM');
        IF (v_month + INTERVAL '1 month') <= v_cutoff THEN
            EXECUTE format(
                'WITH doomed AS (SELECT user_id, MAX(rev) AS max_rev FROM public.%I GROUP BY user_id) ' ||
                'UPDATE public.user_sync_state s SET min_available_rev = GREATEST(s.min_available_rev, d.max_rev), updated_at = now() ' ||
                'FROM doomed d WHERE s.user_id = d.user_id',
                v_part.part_name
            );
            EXECUTE format('DROP TABLE IF EXISTS public.%I', v_part.part_name);
            v_dropped := v_dropped + 1;
        END IF;
    END LOOP;

    FOR v_part IN
        SELECT c.relname AS part_name
        FROM pg_inherits inh
        JOIN pg_class c ON c.oid = inh.inhrelid
        JOIN pg_class p ON p.oid = inh.inhparent
        WHERE p.relname = 'sync_mutations_applied'
          AND c.relname ~ '^sync_mutations_applied_y[0-9]{4}m[0-9]{2}$'
    LOOP
        v_month := to_date(substring(v_part.part_name FROM 'y([0-9]{4}m[0-9]{2})$'), 'YYYY"m"MM');
        IF (v_month + INTERVAL '1 month') <= v_cutoff THEN
            EXECUTE format('DROP TABLE IF EXISTS public.%I', v_part.part_name);
            v_dropped := v_dropped + 1;
        END IF;
    END LOOP;

    RETURN jsonb_build_object('status', 'ok', 'partitions_dropped', v_dropped);
END;
$$;

-- ============================================================================
-- 3. Security Advisor Fixes: public.tracks, anon EXECUTE revokes, search_path, vector
-- ============================================================================
ALTER VIEW public.tracks SET (security_invoker = true);
REVOKE ALL ON public.tracks FROM anon;
GRANT SELECT ON public.tracks TO authenticated, service_role;

REVOKE ALL ON FUNCTION public.checkpoint_active_playback(BIGINT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.checkpoint_active_playback(BIGINT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT) TO authenticated, service_role;

REVOKE ALL ON FUNCTION public.claim_active_playback_epoch(BIGINT, TEXT, TEXT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.claim_active_playback_epoch(BIGINT, TEXT, TEXT, TEXT, TEXT, BIGINT, BIGINT, TEXT, TEXT, TEXT, TEXT, TEXT) TO authenticated, service_role;

REVOKE ALL ON FUNCTION public.telemetry_pull_v5(BIGINT, INT) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.telemetry_pull_v5(BIGINT, INT) TO authenticated, service_role;

REVOKE ALL ON FUNCTION public.get_server_time_ms() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.get_server_time_ms() TO authenticated, service_role;

REVOKE ALL ON FUNCTION public.maintain_sync_v5_partitions(INTERVAL) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.maintain_sync_v5_partitions(INTERVAL) TO service_role;

REVOKE ALL ON FUNCTION public._plane_g_broadcast_head_seq() FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public._tg_bump_activity_head_rev() FROM PUBLIC, anon, authenticated;

ALTER FUNCTION private._compute_blend_member_hash(UUID[]) SET search_path = private, pg_catalog, pg_temp;
ALTER FUNCTION private._plane_g_base62_4(INTEGER) SET search_path = private, pg_catalog, pg_temp;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_extension e JOIN pg_namespace n ON n.oid = e.extnamespace WHERE e.extname = 'vector' AND n.nspname = 'public')
       AND EXISTS (SELECT 1 FROM pg_namespace WHERE nspname = 'extensions') THEN
        ALTER EXTENSION vector SET SCHEMA extensions;
    END IF;
END $$;

-- ============================================================================
-- 4. Performance Advisor Fixes: auth_rls_initplan & unindexed foreign keys
-- ============================================================================
DROP POLICY IF EXISTS user_vault_keys_owner_all ON public.user_vault_keys;
CREATE POLICY user_vault_keys_owner_all
    ON public.user_vault_keys FOR ALL TO authenticated
    USING (user_id = (SELECT auth.uid()))
    WITH CHECK (user_id = (SELECT auth.uid()));

DROP POLICY IF EXISTS user_quotas_owner_select ON public.user_quotas;
CREATE POLICY user_quotas_owner_select
    ON public.user_quotas FOR SELECT TO authenticated
    USING (user_id = (SELECT auth.uid()));

DROP POLICY IF EXISTS vault_folders_owner_select ON public.vault_folders;
CREATE POLICY vault_folders_owner_select
    ON public.vault_folders FOR SELECT TO authenticated
    USING (user_id = (SELECT auth.uid()));

DROP POLICY IF EXISTS vault_files_owner_select ON public.vault_files;
CREATE POLICY vault_files_owner_select
    ON public.vault_files FOR SELECT TO authenticated
    USING (user_id = (SELECT auth.uid()));

DROP POLICY IF EXISTS vault_chunks_owner_select ON public.vault_chunks;
CREATE POLICY vault_chunks_owner_select
    ON public.vault_chunks FOR SELECT TO authenticated
    USING (
        EXISTS (
            SELECT 1 FROM public.vault_files f
            WHERE f.file_id = vault_chunks.file_id
              AND f.user_id = (SELECT auth.uid())
        )
    );

DROP POLICY IF EXISTS vault_sync_log_owner_select ON public.vault_sync_log;
CREATE POLICY vault_sync_log_owner_select
    ON public.vault_sync_log FOR SELECT TO authenticated
    USING (user_id = (SELECT auth.uid()));

CREATE INDEX IF NOT EXISTS idx_blend_track_vetoes_user_id
    ON public.blend_track_vetoes (user_id);
CREATE INDEX IF NOT EXISTS idx_playlist_invites_invitee_user_id
    ON public.playlist_invites (invitee_user_id);
CREATE INDEX IF NOT EXISTS idx_playlist_invites_inviter_id
    ON public.playlist_invites (inviter_id);
CREATE INDEX IF NOT EXISTS idx_playlist_members_added_by
    ON public.playlist_members (added_by);
CREATE INDEX IF NOT EXISTS idx_playlist_reports_playlist_id
    ON public.playlist_reports (playlist_id);
CREATE INDEX IF NOT EXISTS idx_playlist_reports_reporter_id
    ON public.playlist_reports (reporter_id);
CREATE INDEX IF NOT EXISTS idx_vault_chunks_release_pk
    ON public.vault_chunks (release_pk);
CREATE INDEX IF NOT EXISTS idx_vault_files_folder_id
    ON public.vault_files (folder_id);
CREATE INDEX IF NOT EXISTS idx_vault_files_thumb_release_pk
    ON public.vault_files (thumb_release_pk);
CREATE INDEX IF NOT EXISTS idx_vault_folders_parent_id
    ON public.vault_folders (parent_id);

-- ============================================================================
-- 5. Unschedule duplicate pg_cron jobs (guarded when pg_cron is absent in CI)
-- ============================================================================
DO $$
DECLARE
    v_has_dup_presence BOOLEAN := FALSE;
    v_has_dup_plane_b  BOOLEAN := FALSE;
BEGIN
    IF to_regclass('cron.job') IS NOT NULL THEN
        EXECUTE $q$
            SELECT EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'plane_c_sweep_expired_presence')
               AND EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'plane_c_sweep_expired_presence_15m')
        $q$ INTO v_has_dup_presence;

        IF v_has_dup_presence THEN
            EXECUTE $q$SELECT cron.unschedule('plane_c_sweep_expired_presence')$q$;
        END IF;

        EXECUTE $q$
            SELECT EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'plane-b-partition-maintenance')
               AND EXISTS (SELECT 1 FROM cron.job WHERE jobname = 'maintain_plane_b_partitions_daily')
        $q$ INTO v_has_dup_plane_b;

        IF v_has_dup_plane_b THEN
            EXECUTE $q$SELECT cron.unschedule('plane-b-partition-maintenance')$q$;
        END IF;
    END IF;
END $$;
