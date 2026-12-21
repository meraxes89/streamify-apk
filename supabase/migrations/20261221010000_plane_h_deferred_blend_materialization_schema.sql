-- ============================================================================
-- Plane H: Deferred Blend Materialization — Schema, RLS & Orphan Cleanup
-- ============================================================================
-- Commit 1 of Deferred Materialization (Invite-First, Materialize-on-Accept):
--   1. Deletes verified empty 1-person Blend shells (pending/archived,
--      blend_epoch = 0, zero oplog/member/track rows, zero invite uses)
--      across both playlists.deleted = FALSE and playlists.deleted = TRUE.
--   2. Adds playlist_invites.invite_kind ('playlist' | 'blend'), backfills
--      existing Blend invites, and makes playlist_id nullable behind
--      chk_playlist_invites_materialization so only Blend invites may exist
--      before first acceptance.
--   3. Adds complementary partial unique indexes keyed on existing inviter_id
--      (reusing public.playlist_invites.inviter_id -> public.profiles(id)):
--        - uq_playlist_invites_pending_blend_generic (at most 1 per inviter)
--        - uq_playlist_invites_pending_blend_direct  (at most 1 per pair)
--      Existing uq_playlist_invites_pending_target remains intact for
--      materialized invites (playlist_id IS NOT NULL).
--   4. Updates playlist_invites_select_owner RLS so inviters retain SELECT
--      visibility on their unmaterialized invites (playlist_id IS NULL).
-- ============================================================================

-- 1. Purge verified empty 1-person Blend shells before indexing/backfilling.
--    All FKs referencing public.playlists(id) use ON DELETE CASCADE, so
--    paired blend_sessions and unused playlist_invites are removed atomically.
DELETE FROM public.playlists p
USING public.blend_sessions bs
WHERE bs.playlist_id = p.id
  AND p.playlist_kind = 'blend'
  AND bs.status IN ('pending', 'archived')
  AND bs.blend_epoch = 0
  AND NOT EXISTS (
      SELECT 1 FROM public.playlist_oplog po
      WHERE po.playlist_id = p.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM public.playlist_members pm
      WHERE pm.playlist_id = p.id
  )
  AND NOT EXISTS (
      SELECT 1 FROM public.playlist_tracks pt
      WHERE pt.playlist_id = p.id
  )
  AND COALESCE((
      SELECT MAX(pi.used_count) FROM public.playlist_invites pi
      WHERE pi.playlist_id = p.id
  ), 0) = 0;

-- 2. Allow unmaterialized Blend invites while keeping non-Blend invites NOT NULL.
ALTER TABLE public.playlist_invites
    ALTER COLUMN playlist_id DROP NOT NULL;

ALTER TABLE public.playlist_invites
    ADD COLUMN IF NOT EXISTS invite_kind TEXT NOT NULL DEFAULT 'playlist';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conrelid = 'public.playlist_invites'::regclass
          AND conname = 'playlist_invites_invite_kind_check'
    ) THEN
        ALTER TABLE public.playlist_invites
            ADD CONSTRAINT playlist_invites_invite_kind_check
            CHECK (invite_kind IN ('playlist', 'blend'));
    END IF;
END;
$$;

-- Backfill existing Blend invites before enforcing the materialization invariant.
UPDATE public.playlist_invites pi
SET invite_kind = 'blend'
WHERE pi.invite_kind <> 'blend'
  AND EXISTS (
      SELECT 1
      FROM public.blend_sessions bs
      WHERE bs.playlist_id = pi.playlist_id
  );

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conrelid = 'public.playlist_invites'::regclass
          AND conname = 'chk_playlist_invites_materialization'
    ) THEN
        ALTER TABLE public.playlist_invites
            ADD CONSTRAINT chk_playlist_invites_materialization
            CHECK (invite_kind = 'blend' OR playlist_id IS NOT NULL);
    END IF;
END;
$$;

-- 3. Complementary partial unique indexes using existing inviter_id.
--    At most 1 unmaterialized generic Blend invite per inviter.
CREATE UNIQUE INDEX IF NOT EXISTS uq_playlist_invites_pending_blend_generic
    ON public.playlist_invites (inviter_id)
    WHERE invite_kind = 'blend'
      AND playlist_id IS NULL
      AND invitee_user_id IS NULL
      AND status = 'pending';

--    At most 1 unmaterialized targeted Blend invite per (inviter_id, invitee_user_id) pair.
CREATE UNIQUE INDEX IF NOT EXISTS uq_playlist_invites_pending_blend_direct
    ON public.playlist_invites (inviter_id, invitee_user_id)
    WHERE invite_kind = 'blend'
      AND playlist_id IS NULL
      AND invitee_user_id IS NOT NULL
      AND status = 'pending';

-- 4. Update owner SELECT RLS policy for unmaterialized invites (playlist_id IS NULL).
DROP POLICY IF EXISTS playlist_invites_select_owner ON public.playlist_invites;
CREATE POLICY playlist_invites_select_owner ON public.playlist_invites
    FOR SELECT TO authenticated
    USING (
        (playlist_id IS NOT NULL AND private.playlist_role(playlist_id) = 'owner')
        OR (playlist_id IS NULL AND inviter_id = (SELECT auth.uid()))
    );
